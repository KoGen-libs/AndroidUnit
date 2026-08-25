package com.kogen.androidunit

import com.google.devtools.ksp.getClassDeclarationByName
import com.google.devtools.ksp.isPublic
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSTypeArgument
import com.google.devtools.ksp.symbol.Modifier

private const val KO_GEN_UNIT = "com.kogen.androidunit.annotations.KoGenUnit"
private const val ANDROIDX_VIEWMODEL = "androidx.lifecycle.ViewModel"
private const val BASE_MVI_VIEWMODEL = "com.kogen.androidarc.mvi.BaseMviViewModel"

/** Physical subfolder (under this KSP task's own output root) everything this processor writes lands in - lets the Gradle-side relocate step (see app/build.gradle.kts) grab exactly and only these files, leaving anything some *other* KSP processor generated for `main` alone. */
internal const val RELOCATE_STAGING_DIR = "androidunit-relocate"

/**
 * Single-pass design: this only ever runs over `main` (there's no `kspTest` registration at all
 * anymore - see [RELOCATE_STAGING_DIR]'s doc comment and app/build.gradle.kts's relocate task for
 * how the generated files still end up compiled as `test`, not `main`, despite that).
 *
 * This replaces an earlier two-pass design (write a resource manifest from `main`, read it back
 * from a second KSP pass over `test`) that turned out to be unreliable: a KSP pass over `test`
 * asking "what does this `main` class look like" needs the Kotlin Analysis API to resolve a class
 * from a *different* compilation, and that resolution was observed to go stale across separate
 * Gradle daemon invocations - a warm daemon can keep an outdated view of `main`'s compiled output
 * and simply not see a class added since the last build, with no way found to force a refresh
 * short of restarting the daemon. Every step of this processor now runs within `main`'s own KSP
 * pass, resolving things about `main`'s own classes *while compiling them* - the one thing that
 * was never unreliable in the whole investigation, since there's no cross-compilation lookup
 * happening at all anymore.
 */
class AndroidUnitProcessor(private val environment: SymbolProcessorEnvironment) : SymbolProcessor {
    // KSP re-invokes process() for further rounds after new files are generated - this instance
    // lives for the whole task (every round), so tracking what's already been generated here is
    // enough to stop a later round from redoing (and colliding with) an earlier round's own output.
    private val alreadyGenerated = mutableSetOf<String>()

    override fun process(resolver: Resolver): List<KSAnnotated> {
        val targets = resolver.getSymbolsWithAnnotation(KO_GEN_UNIT).filterIsInstance<KSClassDeclaration>().toList()
        if (targets.isEmpty()) return emptyList()

        val viewModelDecl = resolver.getClassDeclarationByName(ANDROIDX_VIEWMODEL)

        targets.forEach { targetDecl ->
            val fqName = targetDecl.qualifiedName!!.asString()
            if (!alreadyGenerated.add(fqName)) return@forEach

            val coroutineScope = targetDecl.annotations
                .first { it.shortName.asString() == "KoGenUnit" }
                .arguments.firstOrNull { it.name?.asString() == "coroutineScope" }?.value as? Boolean
                ?: false

            val params = targetDecl.resolveConstructorParams()
            val isViewModel = viewModelDecl != null && targetDecl.isSubclassOf(viewModelDecl)
            val mviArgs = targetDecl.findBaseMviViewModelArguments()
            // Only ever consulted for a ViewModel with no androidArc connection at all - both
            // branches above already claim every androidArc-linked case first.
            val foreignMviShape = if (isViewModel && mviArgs == null && !targetDecl.hasBaseMviViewModelSomewhereInHierarchy()) {
                targetDecl.findForeignMviShape()
            } else {
                null
            }

            val fileSpec = when {
                mviArgs != null -> {
                    val (actionDecl, stateDecl, effectDecl) = mviArgs
                    generateMviTestBase(targetDecl, params, actionDecl, stateDecl, effectDecl)
                }
                targetDecl.hasBaseMviViewModelSomewhereInHierarchy() -> {
                    // It IS a BaseMviViewModel eventually, so it's definitely a ViewModel too -
                    // just not resolvable as a *direct* subclass, which is what generating the
                    // per-Action tests needs. Real, working scaffolding either way - just less of
                    // it - so this is a warning, not the compile error a totally unresolvable
                    // target (below) gets.
                    environment.logger.warn(
                        "@KoGenUnit on ${targetDecl.qualifiedName?.asString()}: extends $BASE_MVI_VIEWMODEL " +
                            "indirectly - AndroidUnit can only generate per-Action tests when it's the direct " +
                            "superclass. Generated the base scaffolding only (mocks + coroutine scope).",
                    )
                    generateUnitTestBase(targetDecl, params, needsCoroutineScope = true, needsLogMocking = true)
                }
                foreignMviShape != null -> generateForeignMviTestBase(
                    targetDecl, params,
                    foreignMviShape.handlerName, foreignMviShape.actionDecl, foreignMviShape.state,
                )
                else -> generateUnitTestBase(targetDecl, params, needsCoroutineScope = isViewModel || coroutineScope)
            }

            val packagePath = fileSpec.packageName.replace('.', '/')
            environment.codeGenerator.createNewFileByPath(
                dependencies = Dependencies(aggregating = false, targetDecl.containingFile!!),
                path = "$RELOCATE_STAGING_DIR/$packagePath/${fileSpec.name}",
                extensionName = "kt",
            ).writer().use { it.write(fileSpec.toString()) }
        }

        return emptyList()
    }
}

/** [BaseMviViewModel]'s three type arguments, resolved to declarations, in `<Action, State, Effect>` order - `null` if this class doesn't directly extend it. */
private fun KSClassDeclaration.findBaseMviViewModelArguments(): Triple<KSClassDeclaration, KSClassDeclaration, KSClassDeclaration>? {
    for (superTypeRef in superTypes) {
        val type = superTypeRef.resolve()
        val decl = type.declaration as? KSClassDeclaration ?: continue
        if (decl.qualifiedName?.asString() == BASE_MVI_VIEWMODEL) {
            val args = type.arguments.mapNotNull { it.toDeclaration() }
            if (args.size == 3) return Triple(args[0], args[1], args[2])
        }
    }
    return null
}

/** Same idea as [findBaseMviViewModelArguments], but just presence, at any depth - for telling "genuinely not MVI" apart from "MVI, but too indirect to resolve the type arguments" (the latter still deserves a warning, not silence). */
private fun KSClassDeclaration.hasBaseMviViewModelSomewhereInHierarchy(): Boolean =
    superTypes.any { superTypeRef ->
        val decl = superTypeRef.resolve().declaration as? KSClassDeclaration ?: return@any false
        decl.qualifiedName?.asString() == BASE_MVI_VIEWMODEL || decl.hasBaseMviViewModelSomewhereInHierarchy()
    }

private fun KSTypeArgument.toDeclaration(): KSClassDeclaration? = type?.resolve()?.declaration as? KSClassDeclaration

private fun KSClassDeclaration.isSubclassOf(target: KSClassDeclaration): Boolean {
    if (this == target) return true
    return superTypes.any { superTypeRef ->
        val decl = superTypeRef.resolve().declaration
        decl is KSClassDeclaration && decl.isSubclassOf(target)
    }
}

private val STATE_FLOW_QUALIFIED_NAMES = setOf(
    "kotlinx.coroutines.flow.StateFlow",
    "kotlinx.coroutines.flow.MutableStateFlow",
)

/** The one unambiguous public `StateFlow`/`MutableStateFlow`-typed property [findForeignMviShape] found - see its doc comment. */
internal data class ForeignMviState(val propertyName: String, val stateDecl: KSClassDeclaration)

/** [findForeignMviShape]'s result - see that function's doc comment for what each part is and how it was found. */
internal data class ForeignMviShape(
    val handlerName: String,
    val actionDecl: KSClassDeclaration,
    val state: ForeignMviState?,
)

/**
 * Structural best-effort detection of an MVI-like shape on a ViewModel that has no androidArc
 * connection at all - only ever consulted once [findBaseMviViewModelArguments] and
 * [hasBaseMviViewModelSomewhereInHierarchy] have both already said "no" for [this] class. KSP
 * exposes signatures, not function bodies, so this only ever looks at shapes, never at what a
 * function's body actually does:
 *
 * - the handler: the one public function declared directly on [this] with exactly one value
 *   parameter typed as a sealed class/interface. That parameter's type is the Action. This is
 *   required - zero or more than one candidate means [this] isn't MVI-shaped at all, `null`.
 * - the state: the one public property, declared on [this] OR inherited from a superclass (a
 *   shared MVI base class almost always exposes it there, not redeclared per subclass - real
 *   codebases confirmed this), typed `StateFlow<X>` or `MutableStateFlow<X>`. That `X` is the
 *   State. This is optional - a shared base class exposing more than one such property (e.g. a
 *   separate error-state channel alongside the main one) is common enough in practice that
 *   requiring exactly one here would silently disqualify the whole class. Zero or ambiguous
 *   candidates just means no typed state - not a reason to give up on the Action/handler tests
 *   themselves, so this half is `null` rather than failing the whole shape.
 */
private fun KSClassDeclaration.findForeignMviShape(): ForeignMviShape? {
    val (handlerName, actionDecl) = declarations
        .filterIsInstance<KSFunctionDeclaration>()
        .filter { it.isPublic() }
        .mapNotNull { function ->
            val paramDecl = function.parameters.singleOrNull()
                ?.type?.resolve()?.declaration as? KSClassDeclaration
                ?: return@mapNotNull null
            if (paramDecl.actionVariants().isEmpty()) return@mapNotNull null
            function.simpleName.asString() to paramDecl
        }
        .singleOrNull() ?: return null

    val state = getAllProperties()
        .filter { it.isPublic() }
        .mapNotNull { property ->
            val type = property.type.resolve()
            if (type.declaration.qualifiedName?.asString() !in STATE_FLOW_QUALIFIED_NAMES) return@mapNotNull null
            val resolvedStateDecl = type.arguments.singleOrNull()?.toDeclaration() ?: return@mapNotNull null
            ForeignMviState(property.simpleName.asString(), resolvedStateDecl)
        }
        .singleOrNull()

    return ForeignMviShape(handlerName, actionDecl, state)
}

/**
 * One Action variant to generate a test for: [decl] is the actual leaf class/object to construct
 * and reference, [testName] is what to build every generated identifier from (`on$testName`,
 * `create$testName`, `verify$testName`) - [decl]'s own [KSClassDeclaration.simpleName] only for a
 * flat (single-level) Action; for a leaf found under an intermediate sealed group (see
 * [actionVariants]'s doc comment) it's that group's name prepended, since two different groups can
 * otherwise declare a same-named leaf (a real codebase has both `PeriodDialogEvent.OnDismiss` and
 * `SellingPointDialogEvent.OnDismiss`) - using bare [KSClassDeclaration.simpleName] for both would
 * generate two identically-named functions, a real redeclaration error.
 */
internal data class ActionVariant(val decl: KSClassDeclaration, val testName: String)

/**
 * The Action's variants, for enumeration purposes - a real `sealed` type's subclasses via
 * [getSealedSubclasses], or, for a plain (non-sealed) interface/class, every class/object declared
 * directly inside it that actually implements/extends it. The latter doesn't pretend to be a
 * *complete* enumeration the way `sealed` is compiler-enforced to be - a non-sealed type could
 * have implementations elsewhere, not nested inside it, and those are missed - but a real codebase
 * confirmed this exact "non-sealed interface, only ever implemented by data classes nested inside
 * it" shape is a real, common convention (e.g. `interface LentaViewEvent { data class
 * GenerateFileByUrl(...) : LentaViewEvent; ... }`), and generating a test per nested variant found
 * is strictly more useful than refusing to generate anything at all because it isn't `sealed`.
 *
 * Each direct subclass found is then flattened via [leafActionVariants] - a real codebase confirmed
 * a direct sealed subclass can itself be another sealed type grouping its own sub-variants (e.g.
 * `HistoryViewEvent`'s `PeriodDialogEvent`/`SellingPointDialogEvent`, each sealed with a dozen
 * leaves of their own) - treating that intermediate node as if it were itself a leaf generated a
 * reference to a sealed type in value position, which doesn't compile at all ("Unresolved
 * reference"), confirmed by actually building against that real code.
 *
 * Used by both `generateForeignMviTestBase` and androidArc's own `generateMviTestBase` - the
 * two-level-sealed-group flattening and same-leaf-name collision only ever surfaced in a
 * `generateForeignMviTestBase` target (a real non-androidArc production `Event` type), but the
 * underlying `getSealedSubclasses()`-is-one-level-only limitation applies identically to any
 * sealed Action, androidArc-linked or not - both call sites go through this now.
 */
internal fun KSClassDeclaration.actionVariants(): List<ActionVariant> {
    val direct = if (Modifier.SEALED in modifiers) {
        getSealedSubclasses().toList()
    } else {
        val selfName = qualifiedName?.asString()
        declarations.filterIsInstance<KSClassDeclaration>()
            .filter { nested -> nested.superTypes.any { it.resolve().declaration.qualifiedName?.asString() == selfName } }
            .toList()
    }
    return direct.flatMap { it.leafActionVariants(prefix = "") }
}

/** [this] itself (as an [ActionVariant] named from [prefix] + its own simple name), if it isn't further sealed - or, if it is, its own [getSealedSubclasses] recursively flattened down to genuine leaves, each named from [prefix] + this group's name + its own name. See [actionVariants]'s doc comment for why this recursion and naming exist. */
private fun KSClassDeclaration.leafActionVariants(prefix: String): List<ActionVariant> {
    val name = prefix + simpleName.asString()
    return if (Modifier.SEALED in modifiers) {
        getSealedSubclasses().flatMap { it.leafActionVariants(prefix = name) }.toList()
    } else {
        listOf(ActionVariant(this, name))
    }
}
