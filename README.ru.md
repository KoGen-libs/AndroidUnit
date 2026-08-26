[![Maven Central](https://img.shields.io/maven-central/v/io.github.eugenprog/androidunit)](https://central.sonatype.com/artifact/io.github.eugenprog/androidunit)

# AndroidUnit: Руководство пользователя

**AndroidUnit** — KSP-процессор аннотаций, который генерирует шаблонный код юнит-тестов для Kotlin/Android-классов. Повесьте `@KoGenUnit` на класс в `main` — AndroidUnit определит его форму и сгенерирует абстрактный базовый тестовый класс с уже настроенными моками; вы наследуетесь от него и дописываете сами проверки.

[Read in English](README.md)

**Основные принципы:**
* **Одна аннотация:** `@KoGenUnit` прямо на целевом классе. Не нужно поддерживать отдельные объявления на стороне тестов.
* **Масштабируется под форму цели:** обычному классу — замоканные зависимости; `ViewModel` — ещё и настройку coroutine-тестирования; прямому наследнику `BaseMviViewModel` из [androidArc](https://github.com/KoGen-libs/androidArc) — полноценный `@Test` на каждый sealed-подкласс `Action`, плюс хелперы `awaitEffect()`/`assertNoEffect()`.
* **Работает и со своей MVI-архитектурой:** androidArc не обязателен — если AndroidUnit находит одну public-функцию, принимающую sealed Action, он генерирует тот же `@Test`-на-каждый-Action тир и для неё. Если при этом находится ровно одно public-свойство типа `StateFlow`/`MutableStateFlow`, каждый тест получает это состояние типизированным аргументом; иначе тесты всё равно генерируются, просто без типизированного параметра — состояние читаете сами.
* **Никогда не блокирует:** параметр конструктора-интерфейс мокается автоматически; всё остальное (конкретный класс, примитив, `String`) становится абстрактным полем, которое конкретный тест заполняет реальным значением — нет такой формы зависимости, для которой AndroidUnit откажется что-то сгенерировать.

---

## 🚀 Установка

```kotlin
// build.gradle.kts
plugins {
    id("com.google.devtools.ksp") version "<версия, соответствующая вашему Kotlin>"
    id("io.github.eugenprog.androidunit") version "<смотрите бейдж выше>"
}
```

Плагин сам добавляет зависимости `implementation`/`ksp` на AndroidUnit нужной версии и подключает сгенерированные тестовые исходники в соответствующий unit-test source set. KSP подключаете сами (его версия должна соответствовать версии Kotlin вашего проекта) — плагин намеренно не тащит его за собой.

---

## ⚙️ Как пользоваться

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

генерирует `AbstractGreetViewModelTest` с замоканным `repository`, настройкой coroutine-тестирования и одним `@Test onLoad()` на каждый подкласс `GreetAction`. Вы наследуетесь и дописываете недостающее:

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

Параметр конструктора, который AndroidUnit не может замокать (не интерфейс), становится абстрактным полем вместо ошибки компиляции:

```kotlin
@KoGenUnit
class GreetViewModel(
    private val repository: GreetingRepository,
    private val unitSuffix: String, // не интерфейс - замокать нельзя
) : BaseMviViewModel<GreetAction, GreetState, GreetEffect>(GreetState())
```

```kotlin
class GreetViewModelTest : AbstractGreetViewModelTest() {
    override val unitSuffix = "°C" // передайте сами
    // ...
}
```

Нет androidArc? AndroidUnit всё равно даёт тот же тир для вашей собственной MVI-архитектуры, если находит одну public-функцию-хендлер, принимающую sealed Action:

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

генерирует по `@Test` на каждый подкласс `CounterAction`, который вызывает `onAction(...)` напрямую и передаёт в `verifyIncrement()` итоговое `state.value` — типизированным, потому что здесь ровно одно свойство `StateFlow`. Если у базового класса их больше одного (например, отдельный канал для ошибок рядом с основным состоянием), AndroidUnit не может угадать нужное — тесты всё равно сгенерируются, но `verifyIncrement()` будет без параметра; читайте состояние из `viewModel` сами внутри override.

---

## ✨ Демо-приложение

В модуле `app` — по одной цели на каждый тир, для которого AndroidUnit генерирует сценарий: обычный класс, обобщённая `ViewModel`, прямой наследник `BaseMviViewModel` (включая экшен через `wrappedRequest` — реальный асинхронный запрос) и непрямой наследник `BaseMviViewModel`. Запустить его тесты:

```
./gradlew :app:testDebugUnitTest
```

[README](README.md)
