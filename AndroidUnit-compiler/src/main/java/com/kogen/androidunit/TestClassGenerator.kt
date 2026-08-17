package com.kogen.androidunit

import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.ksp.toClassName
import com.squareup.kotlinpoet.ksp.toTypeName

private val MOCKK = MemberName("io.mockk", "mockk")
private val RUN_TEST = MemberName("kotlinx.coroutines.test", "runTest")
private val FLOW_FIRST = MemberName("kotlinx.coroutines.flow", "first")
// UnconfinedTestDispatcher is a top-level *factory function* (like Job()/CoroutineScope()), not a
// class - fine to call via %T (KotlinPoet just needs a qualified name to import, doesn't care
// whether it's a class or function), but wrong to use as a property's declared *type*; TestDispatcher
// is the actual class it returns, for that.
private val UNCONFINED_TEST_DISPATCHER = ClassName("kotlinx.coroutines.test", "UnconfinedTestDispatcher")
private val TEST_DISPATCHER = ClassName("kotlinx.coroutines.test", "TestDispatcher")
private val DISPATCHERS = ClassName("kotlinx.coroutines", "Dispatchers")
// setMain/resetMain are extension functions on Dispatchers - %T alone only imports the receiver
// type, not the extension function itself, so calling them needs their own %M.
private val SET_MAIN = MemberName("kotlinx.coroutines.test", "setMain")
private val RESET_MAIN = MemberName("kotlinx.coroutines.test", "resetMain")
private val BEFORE = ClassName("org.junit", "Before")
private val AFTER = ClassName("org.junit", "After")
private val TEST = ClassName("org.junit", "Test")
private val EXPERIMENTAL_COROUTINES_API = ClassName("kotlinx.coroutines", "ExperimentalCoroutinesApi")
private val WITH_TIMEOUT = MemberName("kotlinx.coroutines", "withTimeout")
private val WITH_TIMEOUT_OR_NULL = MemberName("kotlinx.coroutines", "withTimeoutOrNull")
private val LOG_CLASS_NAME = ClassName("android.util", "Log")

/**
 * `BaseMviViewModel.dispatch()` unconditionally calls `Log.d`/`Log.w` before/around
 * `handleAction()` - real, unmocked `android.util.Log` calls throw under plain JUnit (no
 * Robolectric), so any generated test that's going to call `dispatch()` on the target needs this
 * stubbed first. Used unconditionally by [generateMviTestBase] (always dispatches through
 * `BaseMviViewModel`) and conditionally by [generateUnitTestBase] (only for the indirect-inheritance
 * case, which is the only [generateUnitTestBase] caller whose target is a `BaseMviViewModel` too).
 */
private fun CodeBlock.Builder.addLogMockSetup(): CodeBlock.Builder = this
    .addStatement("%M(%T::class)", MemberName("io.mockk", "mockkStatic"), LOG_CLASS_NAME)
    // any() resolves via the implicit MockKMatcherScope receiver inside every { } - a member, not
    // a top-level function, so it needs no import (same as our hand-written androidArc test uses
    // it) - %M here would force a bogus top-level `import io.mockk.any` that doesn't resolve to
    // anything.
    .addStatement(
        "%M { %T.d(any(), any()) } returns 0",
        MemberName("io.mockk", "every"), LOG_CLASS_NAME,
    )
    .addStatement(
        "%M { %T.w(any(), any<%T>(), any()) } returns 0",
        MemberName("io.mockk", "every"), LOG_CLASS_NAME, ClassName("kotlin", "String"),
    )

private fun CodeBlock.Builder.addLogMockTeardown(): CodeBlock.Builder =
    addStatement("%M(%T::class)", MemberName("io.mockk", "unmockkStatic"), LOG_CLASS_NAME)

/**
 * One of the target class's primary constructor parameters, resolved to how the generated test
 * will supply it. [Mocked] for an interface-typed parameter - the only shape AndroidUnit knows how
 * to fake a meaningful stand-in for automatically. [UserSupplied] for everything else (a concrete
 * class, a primitive, `String`, an enum, whatever) - there's no way to auto-generate a sensible
 * fake for an arbitrary type, and for plain values (a `String` API key, say) a fake wouldn't even
 * make sense, so instead of refusing to generate anything at all, the generated abstract test class
 * gets one more abstract member the concrete test must fill in with a real value - the same shape
 * already used for per-action test data like `createX()`.
 */
sealed class ConstructorParam {
    abstract val name: String
    abstract val type: TypeName

    data class Mocked(override val name: String, override val type: TypeName) : ConstructorParam()
    data class UserSupplied(override val name: String, override val type: TypeName) : ConstructorParam()
}

/** Resolves [this] class's primary constructor parameters - never fails; see [ConstructorParam]. */
fun KSClassDeclaration.resolveConstructorParams(): List<ConstructorParam> =
    primaryConstructor?.parameters.orEmpty().map { param ->
        val type = param.type.resolve()
        val decl = type.declaration as? KSClassDeclaration
        val name = param.name!!.asString()
        val typeName = type.toTypeName()
        if (decl != null && decl.classKind == ClassKind.INTERFACE) {
            ConstructorParam.Mocked(name, typeName)
        } else {
            ConstructorParam.UserSupplied(name, typeName)
        }
    }

/** Adds one property per [params] to [this] builder - a relaxed mock for [ConstructorParam.Mocked], an abstract member the concrete test must override for [ConstructorParam.UserSupplied]. */
private fun TypeSpec.Builder.addConstructorParamProperties(params: List<ConstructorParam>): TypeSpec.Builder {
    params.forEach { param ->
        val propertyBuilder = PropertySpec.builder(param.name, param.type).addModifiers(KModifier.PROTECTED)
        when (param) {
            is ConstructorParam.Mocked -> propertyBuilder.initializer(CodeBlock.of("%M(relaxed = true)", MOCKK))
            is ConstructorParam.UserSupplied -> propertyBuilder.addModifiers(KModifier.ABSTRACT)
        }
        addProperty(propertyBuilder.build())
    }
    return this
}

/** Every generated file's fixed header comment. */
private fun androidUnitFileComment() =
    "Generated by AndroidUnit. Do not edit - regenerated on every build.\n" +
        "Override the abstract methods below to fill in the actual test logic."

/**
 * Tier 0/1 (`@KoGenUnit`): mocks every [params] dependency and constructs [target] from them in a
 * generated `setUp()`. [needsCoroutineScope] (either the annotation's own `coroutineScope = true`,
 * or - unconditionally - [target] being a ViewModel, which [AndroidUnitProcessor] already
 * determined before calling this) adds the `Dispatchers.setMain`/`resetMain` swap.
 */
fun generateUnitTestBase(
    target: KSClassDeclaration,
    params: List<ConstructorParam>,
    needsCoroutineScope: Boolean,
    needsLogMocking: Boolean = false,
): FileSpec {
    val packageName = target.packageName.asString()
    val targetClassName = target.toClassName()
    val abstractClassName = "Abstract${target.simpleName.asString()}Test"

    val classBuilder = TypeSpec.classBuilder(abstractClassName)
        .addModifiers(KModifier.ABSTRACT)
        .addKdoc(androidUnitFileComment())
        .addConstructorParamProperties(params)

    if (needsCoroutineScope) {
        classBuilder.addProperty(
            PropertySpec.builder("dispatcher", TEST_DISPATCHER)
                .addModifiers(KModifier.PROTECTED)
                .initializer(CodeBlock.of("%T()", UNCONFINED_TEST_DISPATCHER))
                .build(),
        )
    }

    classBuilder.addProperty(
        PropertySpec.builder("subject", targetClassName)
            .addModifiers(KModifier.PROTECTED)
            .mutable(true)
            .addModifiers(KModifier.LATEINIT)
            .build(),
    )

    val setUpBody = CodeBlock.builder()
    if (needsCoroutineScope) {
        setUpBody.addStatement("%T.%M(dispatcher)", DISPATCHERS, SET_MAIN)
    }
    if (needsLogMocking) {
        setUpBody.addLogMockSetup()
    }
    setUpBody.addStatement("subject = %T(${params.joinToString(", ") { it.name }})", targetClassName)
    classBuilder.addFunction(
        FunSpec.builder("setUp")
            .addModifiers(KModifier.OPEN)
            .addAnnotation(BEFORE)
            .addCode(setUpBody.build())
            .build(),
    )

    if (needsCoroutineScope) {
        val tearDownBody = CodeBlock.builder()
        if (needsLogMocking) {
            tearDownBody.addLogMockTeardown()
        }
        tearDownBody.addStatement("%T.%M()", DISPATCHERS, RESET_MAIN)
        classBuilder.addFunction(
            FunSpec.builder("tearDown")
                .addModifiers(KModifier.OPEN)
                .addAnnotation(AFTER)
                .addCode(tearDownBody.build())
                .build(),
        )
    }

    val fileBuilder = FileSpec.builder(packageName, abstractClassName)
    if (needsCoroutineScope) {
        fileBuilder.addAnnotation(
            com.squareup.kotlinpoet.AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
                .addMember("%T::class", EXPERIMENTAL_COROUTINES_API)
                .build(),
        )
    }
    return fileBuilder.addType(classBuilder.build()).build()
}

/** One sealed subclass of an Action/Effect type - just enough to generate a dispatch call and, if it takes constructor parameters, an abstract factory for them. */
private fun KSClassDeclaration.mockableConstructorParams() =
    primaryConstructor?.parameters.orEmpty().map { it.name!!.asString() to it.type.resolve().toTypeName() }

/**
 * Tier 2 (`@KoGenMviUnit`): everything [generateUnitTestBase] would (mocks + coroutine scope,
 * always), plus one `@Test` per sealed subclass of [actionDecl], and `awaitEffect`/`assertNoEffect`
 * helpers built on [effectDecl].
 */
fun generateMviTestBase(
    target: KSClassDeclaration,
    params: List<ConstructorParam>,
    actionDecl: KSClassDeclaration,
    stateDecl: KSClassDeclaration,
    effectDecl: KSClassDeclaration,
): FileSpec {
    val packageName = target.packageName.asString()
    val targetClassName = target.toClassName()
    val stateClassName = stateDecl.toClassName()
    val effectClassName = effectDecl.toClassName()
    val abstractClassName = "Abstract${target.simpleName.asString()}Test"

    val classBuilder = TypeSpec.classBuilder(abstractClassName)
        .addModifiers(KModifier.ABSTRACT)
        .addKdoc(androidUnitFileComment())
        .addAnnotation(
            com.squareup.kotlinpoet.AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
                .addMember("%T::class", EXPERIMENTAL_COROUTINES_API)
                .build(),
        )
        .addConstructorParamProperties(params)

    classBuilder.addProperty(
        PropertySpec.builder("dispatcher", TEST_DISPATCHER)
            .addModifiers(KModifier.PROTECTED)
            .initializer(CodeBlock.of("%T()", UNCONFINED_TEST_DISPATCHER))
            .build(),
    )
    classBuilder.addProperty(
        PropertySpec.builder("viewModel", targetClassName)
            .addModifiers(KModifier.PROTECTED)
            .mutable(true)
            .addModifiers(KModifier.LATEINIT)
            .build(),
    )

    val setUpBody = CodeBlock.builder()
        .addStatement("%T.%M(dispatcher)", DISPATCHERS, SET_MAIN)
        .addLogMockSetup()
        .addStatement("viewModel = %T(${params.joinToString(", ") { it.name }})", targetClassName)
    classBuilder.addFunction(
        FunSpec.builder("setUp")
            .addModifiers(KModifier.OPEN)
            .addAnnotation(BEFORE)
            .addCode(setUpBody.build())
            .build(),
    )
    classBuilder.addFunction(
        FunSpec.builder("tearDown")
            .addModifiers(KModifier.OPEN)
            .addAnnotation(AFTER)
            .addCode(CodeBlock.builder().addLogMockTeardown().addStatement("%T.%M()", DISPATCHERS, RESET_MAIN).build())
            .build(),
    )

    actionDecl.getSealedSubclasses().forEach { variant ->
        val variantName = variant.simpleName.asString()
        val actionClassName = actionDecl.toClassName().nestedClass(variantName)
        val ctorParams = variant.mockableConstructorParams()

        val dispatchExpr: CodeBlock
        if (ctorParams.isEmpty()) {
            dispatchExpr = CodeBlock.of("%T", actionClassName)
        } else {
            classBuilder.addFunction(
                FunSpec.builder("create$variantName")
                    .addModifiers(KModifier.PROTECTED, KModifier.ABSTRACT)
                    .returns(actionClassName)
                    .build(),
            )
            dispatchExpr = CodeBlock.of("create$variantName()")
        }

        classBuilder.addFunction(
            FunSpec.builder("arrange$variantName")
                .addModifiers(KModifier.PROTECTED, KModifier.OPEN)
                .addKdoc("Override to stub mocks before this action dispatches - a no-op by default, only needed if the action's handling actually reads one of the mocked dependencies.")
                .build(),
        )
        classBuilder.addFunction(
            FunSpec.builder("on$variantName")
                .addAnnotation(TEST)
                .addCode(
                    CodeBlock.builder()
                        .beginControlFlow("return %M(dispatcher)", RUN_TEST)
                        .addStatement("arrange$variantName()")
                        .addStatement("viewModel.dispatch(%L)", dispatchExpr)
                        // dispatch() returns as soon as handleAction() does, which for a
                        // wrappedRequest-backed action is *before* its background work is done -
                        // awaitIdle() is the same regardless of whether this specific action was
                        // actually synchronous (then there's nothing to await, it returns at once).
                        .addStatement("viewModel.awaitIdle()")
                        .addStatement("verify$variantName(viewModel.state.value)")
                        .endControlFlow()
                        .build(),
                )
                .build(),
        )
        classBuilder.addFunction(
            FunSpec.builder("verify$variantName")
                .addModifiers(KModifier.PROTECTED, KModifier.ABSTRACT)
                .addModifiers(KModifier.SUSPEND)
                .addParameter("state", stateClassName)
                .build(),
        )
    }

    classBuilder.addFunction(
        FunSpec.builder("awaitEffect")
            .addModifiers(KModifier.PROTECTED, KModifier.SUSPEND)
            .addParameter(
                com.squareup.kotlinpoet.ParameterSpec.builder("timeoutMs", ClassName("kotlin", "Long"))
                    .defaultValue("2_000")
                    .build(),
            )
            .returns(effectClassName)
            .addKdoc("Waits (with [timeoutMs]) for the next effect [viewModel] emits - call from inside a verifyX() override right after dispatching, if that action is expected to emit one.")
            .addStatement("return %M(timeoutMs) { viewModel.effects.%M() }", WITH_TIMEOUT, FLOW_FIRST)
            .build(),
    )
    classBuilder.addFunction(
        FunSpec.builder("assertNoEffect")
            .addModifiers(KModifier.PROTECTED, KModifier.SUSPEND)
            .addParameter(
                com.squareup.kotlinpoet.ParameterSpec.builder("timeoutMs", ClassName("kotlin", "Long"))
                    .defaultValue("1_000")
                    .build(),
            )
            .addKdoc("Asserts no effect arrives within [timeoutMs] - use for actions that must NOT emit one.")
            .addStatement("val effect = %M(timeoutMs) { viewModel.effects.%M() }", WITH_TIMEOUT_OR_NULL, FLOW_FIRST)
            .addStatement("check(effect == null) { %P }", "Expected no effect, but got \$effect")
            .build(),
    )

    return FileSpec.builder(packageName, abstractClassName).addType(classBuilder.build()).build()
}
