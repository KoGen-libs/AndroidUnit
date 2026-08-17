package com.kogen.androidunit

import com.google.devtools.ksp.getClassDeclarationByName
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSTypeArgument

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
