# Changelog

All notable changes to this project are documented here. Format loosely follows
[Keep a Changelog](https://keepachangelog.com/en/1.0.0/).

## [Unreleased]

### Added
- `@KoGenUnit` annotation and single-pass KSP processor (`AndroidUnit-compiler`): generates an
  abstract test base for the annotated class, scaling with its shape - plain class (mocked
  interface dependencies), `ViewModel` (adds coroutine-test wiring), direct `BaseMviViewModel`
  subclass (adds a `@Test` per sealed `Action` subclass, plus `awaitEffect()`/`assertNoEffect()`).
  Indirect `BaseMviViewModel` inheritance gets a warning plus base-tier scaffolding instead of full
  per-Action generation.
- Same per-Action treatment for a ViewModel that isn't connected to androidArc at all, as long as
  its shape can be found structurally: a public function taking a sealed Action type, resolved
  unambiguously (zero or more than one candidate just means this tier doesn't apply, falling back
  to the plain-ViewModel tier instead). When exactly one public `StateFlow`/`MutableStateFlow`
  property is also found, each generated test passes its value into `verifyX(state)`, typed;
  otherwise the same tests still generate, just with a plain `verifyX()` - state stays reachable
  directly off the ViewModel instance. A sealed Action's own direct subclass that's itself sealed
  (grouping further sub-variants) is flattened recursively down to real leaves, with generated
  names built from the full group path to avoid collisions between same-named leaves under
  different groups.
- `AndroidUnit-gradle-plugin`: applies AndroidUnit's own `implementation`/`ksp` dependencies at a
  matching version, plus `testImplementation` for the mockk/coroutines-test/junit versions the
  generated test code itself requires, and wires the generated test sources (staged under `main`'s
  own KSP output) into the matching unit-test source set - across every build type, for both
  `com.android.application` and `com.android.library` consumers.
- The generated abstract test class matches its target's own visibility - an `internal` target
  gets an `internal` test base, not `public`.
- Constructor parameter resolution: an interface-typed parameter is mocked automatically; anything
  else (a concrete class, a primitive, `String`) becomes an abstract member the concrete test
  fills in with a real value, instead of a compile error.
- Demo app (`app` module) with one target per tier: `IdGenerator`/`GreetingFormatter` (plain
  class), `CounterViewModel` (generic `ViewModel`), `StatusViewModel`/`WeatherViewModel` (direct
  `BaseMviViewModel`, the latter exercising a real `wrappedRequest`-backed async action), and
  `PingViewModel` (indirect `BaseMviViewModel` inheritance).

- `AndroidUnit-compiler` unit test suite (via `kctfork`, real KSP2 execution against source-only
  stand-ins for `androidx.lifecycle.ViewModel`/`BaseMviViewModel`): covers every tier's constructor
  param resolution (interface mocked, non-interface left abstract, zero-arg), `coroutineScope`
  wiring (explicit and auto-detected), full per-Action generation with `awaitIdle()`, the
  indirect-inheritance warning with Log-mocked base-tier fallback, the non-androidArc per-Action
  tier (unambiguous and ambiguous handler/state resolution, non-sealed Action types with variants
  nested directly inside them, multi-level sealed Action hierarchies with same-named leaves under
  different groups), and `internal` targets getting an `internal` test base. Verified further
  against a real, unrelated production codebase's own MVI setup (not androidArc) - every
  structurally-detected target's generated test actually compiles.
- `AndroidUnit-gradle-plugin` functional test suite (via Gradle TestKit, against the plugin's real
  compiled classes): the "KSP must be applied" error, the dependency-adding logic once KSP is
  present (including the `testImplementation` deps generated tests need), and that the added
  dependencies' version actually comes from the generated version-properties resource rather than
  a hardcoded value.

### Known limitations
- Never verified on Windows, or via an Android-Studio-driven (as opposed to `gradlew`-driven)
  build.
- The gradle-plugin test suite doesn't cover the relocate/exclude/source wiring itself end to end
  (that needs a real Android consumer resolving AndroidUnit's own dependencies for real) - that
  path is verified manually only, against a `mavenLocal` publish, for both a
  `com.android.application` and a `com.android.library` consumer.
- The non-androidArc per-Action tier only recognizes state exposed as `StateFlow`/`MutableStateFlow`
  - not `LiveData`. A non-sealed Action type's variants are only found if they're nested directly
  inside it; an implementation declared elsewhere is missed.
- No generated test has actually been run against a real, unrelated production ViewModel yet -
  verification so far is compile-only (real KSP execution producing code that compiles cleanly),
  not runtime behavior.
