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
        assertThat(generated).contains("protected open val repo: Repo = mockk(relaxed = true)")
        assertThat(generated).contains("subject = Formatter(repo)")
        // Tier 0 - no coroutine scope, no Log mocking, since there's no ViewModel/coroutineScope in play.
        assertThat(generated).doesNotContain("setMain")
        assertThat(generated).doesNotContain("mockkStatic")
    }

    @Test
    fun `a mocked constructor-param property is open, so a concrete test can override it with its own pre-configured mock`() {
        // Real-world need this covers: a target that collects a constructor-param dependency's
        // own Flow property in init {} (state that comes from observing that dependency, not just
        // from calling it inside an Action handler) needs the concrete test to hand it a
        // pre-stubbed mock *before* setUp() constructs the target - a plain (non-open) val gives
        // no way to do that at all. Compiles a concrete test overriding the mocked property for
        // real, rather than just checking the generated text, since the previous non-open val
        // would only fail at the point a real subclass actually tries to override it.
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
            SourceFile.kotlin(
                "FormatterTest.kt",
                """
                package test
                import io.mockk.every
                import io.mockk.mockk

                class FormatterTest : AbstractFormatterTest() {
                    override val repo: Repo = mockk(relaxed = true) {
                        every { greet() } returns "configured before setUp()"
                    }
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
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
    fun `a direct BaseMviViewModel subclass with a two-level sealed Action hierarchy is flattened too, same as the foreign path`() {
        // The same real-world shape as the foreign-MVI regression test above (a direct sealed
        // subclass that's itself sealed, with a same-named leaf under two different groups) -
        // getSealedSubclasses() being one-level-only isn't specific to non-androidArc targets.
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

                sealed interface GreetAction : UiAction {
                    data object LoadMore : GreetAction
                    sealed interface DialogAction : GreetAction {
                        data object OnDismiss : DialogAction
                    }
                    sealed interface MenuAction : GreetAction {
                        data object OnDismiss : MenuAction
                    }
                }
                data class GreetState(val message: String = "") : UiState
                sealed interface GreetEffect : UiEffect

                @KoGenUnit
                class GreetViewModel :
                    BaseMviViewModel<GreetAction, GreetState, GreetEffect>(GreetState()) {
                    override fun handleAction(action: GreetAction) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractGreetViewModelTest.kt")
        assertThat(generated).contains("fun onLoadMore(): Unit")
        assertThat(generated).contains("fun onDialogActionOnDismiss(): Unit")
        assertThat(generated).contains("fun onMenuActionOnDismiss(): Unit")
    }

    @Test
    fun `an internal target class gets an internal abstract test class, not public`() {
        // A real internal ViewModel in production code confirmed (by actually building against
        // it) that a public/protected member referencing its internal type doesn't compile at
        // all - "exposes its 'internal' type" - unless the generated class matches its visibility.
        val result = compile(
            SourceFile.kotlin(
                "Formatter.kt",
                """
                package test
                import com.kogen.androidunit.annotations.KoGenUnit

                interface Repo { fun greet(): String }

                @KoGenUnit
                internal class Formatter(private val repo: Repo)
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractFormatterTest.kt")
        assertThat(generated).contains("internal abstract class AbstractFormatterTest")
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
    fun `a ViewModel with no androidArc connection but a matching Action-handler-state shape gets per-Action tests too`() {
        val result = compile(
            SourceFile.kotlin(
                "ForeignViewModel.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit
                import kotlinx.coroutines.flow.MutableStateFlow
                import kotlinx.coroutines.flow.StateFlow

                sealed interface ForeignAction {
                    data class Load(val id: Int) : ForeignAction
                    data object Clear : ForeignAction
                }
                data class ForeignState(val value: String = "")

                @KoGenUnit
                class ForeignViewModel : ViewModel() {
                    private val _state = MutableStateFlow(ForeignState())
                    val state: StateFlow<ForeignState> = _state
                    fun onAction(action: ForeignAction) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractForeignViewModelTest.kt")
        assertThat(generated).contains("fun onLoad(): Unit")
        assertThat(generated).contains("fun onClear(): Unit")
        assertThat(generated).contains("viewModel.onAction(")
        assertThat(generated).contains("viewModel.state.value")
        assertThat(generated).contains("protected abstract fun createLoad(): ForeignAction.Load")
        // Clear has no constructor params, so it must NOT get a createClear() abstract factory.
        assertThat(generated).doesNotContain("createClear")
        // No dispatch()/awaitIdle() contract outside androidArc, and neither Log-mocking nor
        // effect helpers are structurally detectable here.
        assertThat(generated).doesNotContain("awaitIdle")
        assertThat(generated).doesNotContain("mockkStatic")
        assertThat(generated).doesNotContain("fun awaitEffect(")
    }

    @Test
    fun `a public property typed MutableStateFlow, not just StateFlow, is also recognized as state`() {
        val result = compile(
            SourceFile.kotlin(
                "ForeignViewModel.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit
                import kotlinx.coroutines.flow.MutableStateFlow

                sealed interface ForeignAction { data object Ping : ForeignAction }
                data class ForeignState(val value: String = "")

                @KoGenUnit
                class ForeignViewModel : ViewModel() {
                    val state: MutableStateFlow<ForeignState> = MutableStateFlow(ForeignState())
                    fun onAction(action: ForeignAction) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractForeignViewModelTest.kt")
        assertThat(generated).contains("fun onPing(): Unit")
        assertThat(generated).contains("viewModel.state.value")
    }

    @Test
    fun `a private handler-shaped function is ignored, so the one public candidate still resolves unambiguously`() {
        val result = compile(
            SourceFile.kotlin(
                "ForeignViewModel.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit
                import kotlinx.coroutines.flow.StateFlow
                import kotlinx.coroutines.flow.MutableStateFlow

                sealed interface ForeignAction { data object Ping : ForeignAction }
                sealed interface InternalAction { data object Hidden : InternalAction }
                data class ForeignState(val value: String = "")

                @KoGenUnit
                class ForeignViewModel : ViewModel() {
                    private val _state = MutableStateFlow(ForeignState())
                    val state: StateFlow<ForeignState> = _state
                    fun onAction(action: ForeignAction) {}
                    private fun onInternal(action: InternalAction) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractForeignViewModelTest.kt")
        assertThat(generated).contains("fun onPing(): Unit")
        assertThat(generated).contains("viewModel.onAction(")
    }

    @Test
    fun `two candidate handler functions are ambiguous and fall back to base-tier scaffolding only`() {
        val result = compile(
            SourceFile.kotlin(
                "AmbiguousViewModel.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit
                import kotlinx.coroutines.flow.MutableStateFlow
                import kotlinx.coroutines.flow.StateFlow

                sealed interface ActionA { data object X : ActionA }
                sealed interface ActionB { data object Y : ActionB }
                data class SomeState(val value: String = "")

                @KoGenUnit
                class AmbiguousViewModel : ViewModel() {
                    private val _state = MutableStateFlow(SomeState())
                    val state: StateFlow<SomeState> = _state
                    fun onActionA(action: ActionA) {}
                    fun onActionB(action: ActionB) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractAmbiguousViewModelTest.kt")
        assertThat(generated).doesNotContain("@Test")
        assertThat(generated).contains("Dispatchers.setMain(dispatcher)")
    }

    @Test
    fun `two candidate state properties are ambiguous - still generates per-Action tests, just with an untyped verifyX`() {
        val result = compile(
            SourceFile.kotlin(
                "AmbiguousStateViewModel.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit
                import kotlinx.coroutines.flow.MutableStateFlow
                import kotlinx.coroutines.flow.StateFlow

                sealed interface SomeAction { data object Go : SomeAction }
                data class StateOne(val value: String = "")
                data class StateTwo(val value: String = "")

                @KoGenUnit
                class AmbiguousStateViewModel : ViewModel() {
                    val state: StateFlow<StateOne> = MutableStateFlow(StateOne())
                    val extra: StateFlow<StateTwo> = MutableStateFlow(StateTwo())
                    fun onAction(action: SomeAction) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractAmbiguousStateViewModelTest.kt")
        assertThat(generated).contains("fun onGo(): Unit")
        assertThat(generated).contains("viewModel.onAction(")
        // No unambiguous state candidate - verifyGo() must have no parameter, and the call site
        // must not guess which property to read either.
        assertThat(generated).contains("protected abstract suspend fun verifyGo()")
        assertThat(generated).doesNotContain("verifyGo(viewModel")
    }

    @Test
    fun `a handler with no matching state property at all still generates per-Action tests with an untyped verifyX`() {
        val result = compile(
            SourceFile.kotlin(
                "NoStateViewModel.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit

                sealed interface SomeAction { data object Go : SomeAction }

                @KoGenUnit
                class NoStateViewModel : ViewModel() {
                    fun onAction(action: SomeAction) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractNoStateViewModelTest.kt")
        assertThat(generated).contains("fun onGo(): Unit")
        assertThat(generated).contains("protected abstract suspend fun verifyGo()")
    }

    @Test
    fun `a non-sealed Action interface whose only implementations are data classes nested inside it is still enumerated`() {
        // Mirrors a real production type (LentaViewEvent): a plain, non-sealed interface whose
        // only implementations are data classes nested directly inside it - not sealed, so
        // getSealedSubclasses() alone would find nothing, but this closed-in-practice shape is
        // common enough in real code that requiring `sealed` here would silently disqualify it.
        val result = compile(
            SourceFile.kotlin(
                "LentaViewModel.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit

                interface LentaViewEvent {
                    data class GenerateFileByUrl(val title: String, val url: String) : LentaViewEvent
                    data class SaveFile(val title: String, val url: String) : LentaViewEvent
                }

                @KoGenUnit
                class LentaViewModel : ViewModel() {
                    fun handleEvents(event: LentaViewEvent) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractLentaViewModelTest.kt")
        assertThat(generated).contains("fun onGenerateFileByUrl(): Unit")
        assertThat(generated).contains("fun onSaveFile(): Unit")
        assertThat(generated).contains("viewModel.handleEvents(")
        assertThat(generated).contains("protected abstract fun createGenerateFileByUrl(): LentaViewEvent.GenerateFileByUrl")
    }

    @Test
    fun `a two-level sealed Action hierarchy (a direct subclass that is itself sealed) is flattened to real leaves, with collision-free names`() {
        // Mirrors a real production shape (HistoryViewEvent): a direct sealed subclass can itself
        // be sealed, grouping its own further sub-variants - treating that intermediate node as a
        // leaf generated `HistoryViewEvent.PeriodDialogEvent` as a *value*, which doesn't compile
        // at all (a sealed type can't be referenced that way). Two different groups can also
        // declare a same-named leaf (both PeriodDialogEvent and SellingPointDialogEvent have their
        // own `OnDismiss`) - this only compiles at all if the generated names don't collide.
        val result = compile(
            SourceFile.kotlin(
                "ForeignViewModel.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit

                sealed interface ForeignAction {
                    data object LoadMore : ForeignAction
                    sealed interface PeriodDialogEvent : ForeignAction {
                        data object OnDismiss : PeriodDialogEvent
                        data object ShowPeriod : PeriodDialogEvent
                    }
                    sealed interface SellingPointDialogEvent : ForeignAction {
                        data object OnDismiss : SellingPointDialogEvent
                    }
                }

                @KoGenUnit
                class ForeignViewModel : ViewModel() {
                    fun handleEvents(event: ForeignAction) {}
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractForeignViewModelTest.kt")
        assertThat(generated).contains("fun onLoadMore(): Unit")
        assertThat(generated).contains("fun onPeriodDialogEventOnDismiss(): Unit")
        assertThat(generated).contains("fun onPeriodDialogEventShowPeriod(): Unit")
        assertThat(generated).contains("fun onSellingPointDialogEventOnDismiss(): Unit")
        assertThat(generated).contains("viewModel.handleEvents(ForeignAction.PeriodDialogEvent.OnDismiss)")
    }

    @Test
    fun `a shared MVI base class exposing state via an inherited property (never redeclared per subclass) is still found`() {
        // Mirrors a real-world pattern found in production code: a company-wide MVI base class
        // (not androidArc) where every concrete ViewModel overrides the abstract Event handler
        // directly, but the State-exposing property lives only on the shared base and is never
        // redeclared per subclass.
        val result = compile(
            SourceFile.kotlin(
                "Files.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit
                import kotlinx.coroutines.flow.MutableStateFlow
                import kotlinx.coroutines.flow.StateFlow

                interface Event
                interface UiState

                abstract class SharedBase<E : Event, S : UiState> : ViewModel() {
                    abstract fun handleEvents(event: E)
                    protected abstract fun initial(): S
                    private val _viewState = MutableStateFlow<S>(initial())
                    open val viewState: StateFlow<S> = _viewState
                }

                sealed interface SubEvent : Event { data object Go : SubEvent }
                data class SubState(val x: Int = 0) : UiState

                @KoGenUnit
                class Sub : SharedBase<SubEvent, SubState>() {
                    override fun handleEvents(event: SubEvent) {}
                    override fun initial() = SubState()
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractSubTest.kt")
        assertThat(generated).contains("fun onGo(): Unit")
        assertThat(generated).contains("viewModel.handleEvents(")
        assertThat(generated).contains("protected abstract suspend fun verifyGo(state: SubState)")
        assertThat(generated).contains("viewModel.viewState.value")
    }

    @Test
    fun `a shared MVI base exposing two inherited StateFlow properties (main state + a separate error channel) is ambiguous but still generates per-Action tests`() {
        // Mirrors a real-world pattern found in production code even more closely than the
        // previous test: the shared base class exposes a second, unrelated StateFlow (an error
        // channel) alongside the main state - both inherited, neither redeclared per subclass.
        val result = compile(
            SourceFile.kotlin(
                "Files.kt",
                """
                package test
                import androidx.lifecycle.ViewModel
                import com.kogen.androidunit.annotations.KoGenUnit
                import kotlinx.coroutines.flow.MutableStateFlow
                import kotlinx.coroutines.flow.StateFlow

                interface Event
                interface UiState

                abstract class SharedBase<E : Event, S : UiState> : ViewModel() {
                    abstract fun handleEvents(event: E)
                    protected abstract fun initial(): S
                    private val _viewState = MutableStateFlow<S>(initial())
                    open val viewState: StateFlow<S> = _viewState
                    private val _viewError = MutableStateFlow<String?>(null)
                    open val viewError: StateFlow<String?> = _viewError
                }

                sealed interface SubEvent : Event { data object Go : SubEvent }
                data class SubState(val x: Int = 0) : UiState

                @KoGenUnit
                class Sub : SharedBase<SubEvent, SubState>() {
                    override fun handleEvents(event: SubEvent) {}
                    override fun initial() = SubState()
                }
                """.trimIndent(),
            ),
        )

        assertThat(result.exitCode).isEqualTo(KotlinCompilation.ExitCode.OK)
        val generated = result.generatedText("AbstractSubTest.kt")
        // Two candidates (viewState + viewError) - can't pick one, but the Action/handler tests
        // themselves are still generated, just without a typed state parameter.
        assertThat(generated).contains("fun onGo(): Unit")
        assertThat(generated).contains("viewModel.handleEvents(")
        assertThat(generated).contains("protected abstract suspend fun verifyGo()")
        assertThat(generated).doesNotContain("verifyGo(viewModel")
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
