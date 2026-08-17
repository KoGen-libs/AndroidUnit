@file:OptIn(ExperimentalCompilerApi::class)

package com.kogen.androidunit

import com.google.common.truth.Truth.assertThat
import com.tschuchort.compiletesting.JvmCompilationResult
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.kspSourcesDir
import com.tschuchort.compiletesting.kspWithCompilation
import com.tschuchort.compiletesting.symbolProcessorProviders
import com.tschuchort.compiletesting.useKsp2
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.junit.Test

/**
 * Minimal stand-ins for the real androidx.lifecycle/androidArc types [AndroidUnitProcessor] looks
 * for by fully-qualified name. Real fidelity for everything the processor actually inspects
 * (supertypes, type arguments, sealed subclasses) - not real dependencies, since androidArc ships
 * as an AAR, which a plain JVM kotlin-compile-testing classpath can't consume directly. The
 * processor itself only ever does string-based FQN matching, so a source-only stand-in under the
 * same package name is indistinguishable to it from the real thing.
 */
private val VIEWMODEL_STUB = SourceFile.kotlin(
    "ViewModel.kt",
    """
    package androidx.lifecycle
    abstract class ViewModel
    """.trimIndent(),
)

/** Generated scaffolding calls `Log.d`/`Log.w` (via `BaseMviViewModel.dispatch()`) - the real android.util.Log obviously isn't on a plain JVM classpath, so this stand-in just needs to type-check against the generated call shapes; nothing here is ever actually executed. */
private val LOG_STUB = SourceFile.kotlin(
    "Log.kt",
    """
    package android.util
    object Log {
        fun d(tag: String, msg: String): Int = 0
        fun w(tag: String, msg: String, tr: Throwable): Int = 0
    }
    """.trimIndent(),
)

private val MVI_STUBS = SourceFile.kotlin(
    "BaseMviViewModel.kt",
    """
    package com.kogen.androidarc.mvi

    import kotlinx.coroutines.flow.Flow
    import kotlinx.coroutines.flow.MutableStateFlow
    import kotlinx.coroutines.flow.StateFlow
    import kotlinx.coroutines.flow.asStateFlow

    interface UiAction
    interface UiState
    interface UiEffect

    abstract class BaseMviViewModel<A : UiAction, S : UiState, E : UiEffect>(
        initialState: S,
    ) : androidx.lifecycle.ViewModel() {
        private val _state = MutableStateFlow(initialState)
        val state: StateFlow<S> = _state.asStateFlow()
        val effects: Flow<E> get() = throw NotImplementedError()

        fun dispatch(action: A) {}
        protected abstract fun handleAction(action: A)
        protected fun updateState(transform: (S) -> S) {}
        protected fun emitEffect(effect: E) {}
        suspend fun awaitIdle() {}
    }
    """.trimIndent(),
)

/**
 * Runs [AndroidUnitProcessor] over [targetSources] (alongside the library stand-ins above) and
 * returns the raw compile-testing result. `kspWithCompilation = false`: this suite is testing the
 * processor's *decision logic* (which tier, which params get mocked vs left abstract, does the
 * warning fire) via the generated source text, not whether the generated code compiles against a
 * real mockk/JUnit/coroutines-test stack - that end-to-end path is already covered by the demo
 * app's own tests, which really do compile and run it.
 */
/**
 * [JvmCompilationResult.generatedFiles] only reports what actually got *compiled* as output
 * (class files) - with [KotlinCompilation.kspWithCompilation] off, the KSP-generated `.kt` source
 * itself never gets fed into a compile pass, so it doesn't show up there at all. It still lands on
 * disk under the compilation's own [KotlinCompilation.kspSourcesDir] regardless - that's what
 * [CompileResult.generatedText] below actually searches.
 */
private class CompileResult(val jvm: JvmCompilationResult, private val kspSourcesDir: java.io.File) {
    val exitCode get() = jvm.exitCode
    val messages get() = jvm.messages

    fun generatedText(fileName: String): String {
        val file = kspSourcesDir.walkTopDown().firstOrNull { it.name == fileName }
        return file?.readText()
            ?: error(
                "$fileName not found under $kspSourcesDir: ${kspSourcesDir.walkTopDown().map { it.name }.toList()}\n" +
                    "exitCode=${jvm.exitCode}\nmessages:\n${jvm.messages}",
            )
    }
}

private fun compile(vararg targetSources: SourceFile): CompileResult {
    val compilation = KotlinCompilation().apply {
        useKsp2()
        sources = listOf(VIEWMODEL_STUB, LOG_STUB, MVI_STUBS) + targetSources.toList()
        symbolProcessorProviders = mutableListOf(AndroidUnitProcessorProvider())
        inheritClassPath = true
        kspWithCompilation = true
    }
    return CompileResult(compilation.compile(), compilation.kspSourcesDir)
}

class AndroidUnitProcessorTest {

    @Test
    fun `plain class with an interface param gets it mocked`() {
        val result = compile(
            SourceFile.kotlin(
                "Formatter.kt",
                """
                package test
                import com.kogen.androidunit.annotations.KoGenUnit

                interface Repo { fun greet(): String }

                @KoGenUnit
                class Formatter(private val repo: Repo)
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractFormatterTest.kt")
        assertThat(generated).contains("protected val repo: Repo = mockk(relaxed = true)")
        assertThat(generated).contains("subject = Formatter(repo)")
        // Tier 0 - no coroutine scope, no Log mocking, since there's no ViewModel/coroutineScope in play.
        assertThat(generated).doesNotContain("setMain")
        assertThat(generated).doesNotContain("mockkStatic")
    }

    @Test
    fun `plain class with a non-interface param gets an abstract member instead of a compile error`() {
        val result = compile(
            SourceFile.kotlin(
                "Formatter.kt",
                """
                package test
                import com.kogen.androidunit.annotations.KoGenUnit

                interface Repo { fun greet(): String }

                @KoGenUnit
                class Formatter(private val repo: Repo, private val suffix: String)
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractFormatterTest.kt")
        assertThat(generated).contains("protected abstract val suffix: String")
        assertThat(generated).contains("subject = Formatter(repo, suffix)")
    }

    @Test
    fun `coroutineScope = true adds the setMain-resetMain wiring for a non-ViewModel target`() {
        val result = compile(
            SourceFile.kotlin(
                "Reporter.kt",
                """
                package test
                import com.kogen.androidunit.annotations.KoGenUnit

                interface Repo { fun greet(): String }

                @KoGenUnit(coroutineScope = true)
                class Reporter(private val repo: Repo)
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractReporterTest.kt")
        assertThat(generated).contains("Dispatchers.setMain(dispatcher)")
        assertThat(generated).contains("Dispatchers.resetMain()")
    }

    @Test
    fun `a plain androidx ViewModel gets coroutine scope wiring automatically, without coroutineScope = true`() {
        val result = compile(
            SourceFile.kotlin(
                "CounterViewModel.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit

                interface Repo { fun greet(): String }

                @KoGenUnit
                class CounterViewModel(private val repo: Repo) : ViewModel()
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractCounterViewModelTest.kt")
        assertThat(generated).contains("Dispatchers.setMain(dispatcher)")
    }

    @Test
    fun `a direct BaseMviViewModel subclass gets a Test per Action subclass, awaitIdle, and effect helpers`() {
        val result = compile(
            SourceFile.kotlin(
                "GreetViewModel.kt",
                """
                package test
                import com.kogen.androidarc.mvi.BaseMviViewModel
                import com.kogen.androidarc.mvi.UiAction
                import com.kogen.androidarc.mvi.UiEffect
                import com.kogen.androidarc.mvi.UiState
                import com.kogen.androidunit.annotations.KoGenUnit

                interface Repo { fun greet(): String }

                sealed interface GreetAction : UiAction {
                    data class Load(val name: String) : GreetAction
                    data object Clear : GreetAction
                }
                data class GreetState(val message: String = "") : UiState
                sealed interface GreetEffect : UiEffect

                @KoGenUnit
                class GreetViewModel(private val repo: Repo) :
                    BaseMviViewModel<GreetAction, GreetState, GreetEffect>(GreetState()) {
                    override fun handleAction(action: GreetAction) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractGreetViewModelTest.kt")
        assertThat(generated).contains("fun onLoad(): Unit")
        assertThat(generated).contains("fun onClear(): Unit")
        assertThat(generated).contains("viewModel.awaitIdle()")
        assertThat(generated).contains("fun awaitEffect(")
        assertThat(generated).contains("fun assertNoEffect(")
        assertThat(generated).contains("protected abstract fun createLoad(): GreetAction.Load")
        // Clear has no constructor params, so it must NOT get a createClear() abstract factory.
        assertThat(generated).doesNotContain("createClear")
    }

    @Test
    fun `indirect BaseMviViewModel inheritance warns and falls back to base-tier scaffolding with Log mocking`() {
        val result = compile(
            SourceFile.kotlin(
                "PingViewModel.kt",
                """
                package test
                import com.kogen.androidarc.mvi.BaseMviViewModel
                import com.kogen.androidarc.mvi.UiAction
                import com.kogen.androidarc.mvi.UiEffect
                import com.kogen.androidarc.mvi.UiState
                import com.kogen.androidunit.annotations.KoGenUnit

                interface Repo { fun ping(): String }

                sealed interface PingAction : UiAction { data object Ping : PingAction }
                data class PingState(val last: String = "") : UiState
                sealed interface PingEffect : UiEffect

                abstract class MiddleViewModel(repo: Repo) :
                    BaseMviViewModel<PingAction, PingState, PingEffect>(PingState()) {
                    override fun handleAction(action: PingAction) {}
                }

                @KoGenUnit
                class PingViewModel(repo: Repo) : MiddleViewModel(repo)
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        assertThat(result.messages).contains("extends com.kogen.androidarc.mvi.BaseMviViewModel indirectly")
        val generated = result.generatedText("AbstractPingViewModelTest.kt")
        // Base-tier scaffolding only - no per-Action @Test, but real Log mocking (dispatch() calls
        // it internally) - this exact combination was a real bug (crashed with an unmocked
        // android.util.Log call) until AndroidUnitProcessor started passing needsLogMocking=true here.
        assertThat(generated).doesNotContain("@Test")
        assertThat(generated).contains("mockkStatic(Log::class)")
        assertThat(generated).contains("unmockkStatic(Log::class)")
        assertThat(generated).contains("Dispatchers.setMain(dispatcher)")
    }

    @Test
    fun `zero constructor params generate a plain no-arg construction`() {
        val result = compile(
            SourceFile.kotlin(
                "IdGenerator.kt",
                """
                package test
                import com.kogen.androidunit.annotations.KoGenUnit

                @KoGenUnit
                class IdGenerator
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractIdGeneratorTest.kt")
        assertThat(generated).contains("subject = IdGenerator()")
    }
}
