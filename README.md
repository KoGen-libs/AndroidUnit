[![Maven Central](https://img.shields.io/maven-central/v/io.github.eugenprog/androidunit)](https://central.sonatype.com/artifact/io.github.eugenprog/androidunit)

# AndroidUnit: User Guide

**AndroidUnit** is a KSP annotation processor that generates unit test boilerplate for Kotlin/Android classes. Put `@KoGenUnit` on a class in `main` - AndroidUnit inspects its shape and generates an abstract test base with mocks already wired up; you extend it and fill in the actual assertions.

[Читать на русском](README.ru.md)

**Core Principles:**
* **One annotation:** `@KoGenUnit`, placed directly on the target class. No separate test-side declarations to keep in sync.
* **Scales with the target's shape:** a plain class gets mocked dependencies; a `ViewModel` also gets coroutine-test wiring; a direct [androidArc](https://github.com/KoGen-libs/androidArc) `BaseMviViewModel` subclass gets a full `@Test` per sealed `Action` subclass, plus `awaitEffect()`/`assertNoEffect()` helpers.
* **Works with your own MVI setup, too:** no androidArc dependency required - if AndroidUnit can find one public function taking a sealed Action type, it generates the same `@Test`-per-Action tier for it. When it can also find exactly one public `StateFlow`/`MutableStateFlow` property, each test gets that state passed in, typed, ready to assert on; otherwise the tests still generate, just without a typed state parameter - you read state off the ViewModel yourself.
* **Never blocks you:** an interface-typed constructor parameter is mocked automatically; anything else (a concrete class, a primitive, a `String`) becomes an abstract member the concrete test fills in with a real value - there's no dependency shape AndroidUnit refuses to generate something useful for.

---

## 🚀 Installation

```kotlin
// build.gradle.kts
plugins {
    id("com.google.devtools.ksp") version "<a version matching your Kotlin version>"
    id("io.github.eugenprog.androidunit") version "<check the badge above>"
}
```

The plugin adds AndroidUnit's own `implementation`/`ksp` dependencies at its own version, and wires the generated test sources into the matching unit-test source set. Apply KSP yourself (its version has to match your project's Kotlin version) - the plugin deliberately doesn't bundle one.

---

## ⚙️ How to Use

```kotlin
interface GreetingRepository {
    suspend fun greet(name: String): String
}

sealed interface GreetAction : UiAction {
    data class Load(val name: String) : GreetAction
}

data class GreetState(val message: String = "") : UiState
sealed interface GreetEffect : UiEffect

@KoGenUnit
class GreetViewModel(
    private val repository: GreetingRepository,
) : BaseMviViewModel<GreetAction, GreetState, GreetEffect>(GreetState()) {
    override fun handleAction(action: GreetAction) {
        when (action) {
            is GreetAction.Load -> wrappedRequest(
                call = { repository.greet(action.name) },
                onSuccess = { result -> updateState { it.copy(message = result) } },
            )
        }
    }
}
```

generates `AbstractGreetViewModelTest` with a relaxed mock for `repository`, coroutine-test wiring, and one `@Test onLoad()` per `GreetAction` subclass. You extend it and fill in the gaps:

```kotlin
class GreetViewModelTest : AbstractGreetViewModelTest() {
    override fun createLoad() = GreetAction.Load("Eugen")

    override fun arrangeLoad() {
        coEvery { repository.greet("Eugen") } returns "Hello, Eugen"
    }

    override suspend fun verifyLoad(state: GreetState) {
        assertThat(state.message).isEqualTo("Hello, Eugen")
    }
}
```

A constructor parameter AndroidUnit can't mock (not an interface) becomes an abstract member instead of a compile error:

```kotlin
@KoGenUnit
class GreetViewModel(
    private val repository: GreetingRepository,
    private val unitSuffix: String, // not an interface - can't be mocked
) : BaseMviViewModel<GreetAction, GreetState, GreetEffect>(GreetState())
```

```kotlin
class GreetViewModelTest : AbstractGreetViewModelTest() {
    override val unitSuffix = "°C" // supply it yourself
    // ...
}
```

No androidArc? AndroidUnit still gives you the same per-Action tier for your own MVI base class, as long as it can find one public handler function taking a sealed Action type:

```kotlin
sealed interface CounterAction {
    data object Increment : CounterAction
}

@KoGenUnit
class CounterViewModel : ViewModel() {
    val state: StateFlow<CounterState> = _state
    fun onAction(action: CounterAction) { /* ... */ }
}
```

generates one `@Test` per `CounterAction` subclass that calls `onAction(...)` directly and hands `verifyIncrement()` the resulting `state.value` - typed, because there's exactly one `StateFlow` property here to find. If your base class exposes more than one (a separate error-state channel alongside the main one, say), AndroidUnit can't guess which one you mean - the tests still generate, just with a plain `verifyIncrement()` and no state argument; read it off `viewModel` yourself inside the override.

---

## ✨ Demo app

The `app` module has one target per tier AndroidUnit generates scaffolding for - a plain class, a generic `ViewModel`, a direct `BaseMviViewModel` subclass (including one action that goes through `wrappedRequest`, a real async round trip), and an indirect `BaseMviViewModel` subclass. Run its tests with:

```
./gradlew :app:testDebugUnitTest
```

[README.ru](README.ru.md)
