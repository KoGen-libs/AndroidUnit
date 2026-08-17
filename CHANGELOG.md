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
- `AndroidUnit-gradle-plugin`: applies AndroidUnit's own `implementation`/`ksp` dependencies at a
  matching version, and wires the generated test sources (staged under `main`'s own KSP output)
  into the matching unit-test source set - across every build type, for both
  `com.android.application` and `com.android.library` consumers.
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
  wiring (explicit and auto-detected), full per-Action generation with `awaitIdle()`, and the
  indirect-inheritance warning + Log-mocked base-tier fallback - the exact bug found and fixed
  earlier is now a regression test.
- `AndroidUnit-gradle-plugin` functional test suite (via Gradle TestKit, against the plugin's real
  compiled classes): the "KSP must be applied" error, the dependency-adding logic once KSP is
  present, and that the added dependencies' version actually comes from the generated
  version-properties resource rather than a hardcoded value.

### Known limitations
- Requires an unreleased androidArc fix (`wrappedRequest`'s `dispatcher` parameter and
  `awaitIdle()`) to build - see androidArc's own CHANGELOG. Until that ships as a real release,
  this project only builds against a local `mavenLocal` build of that fix.
- Never verified on Windows, or via an Android-Studio-driven (as opposed to `gradlew`-driven)
  build.
- The gradle-plugin test suite doesn't cover the relocate/exclude/source wiring itself end to end
  (that needs a real Android consumer resolving AndroidUnit's own dependencies for real) - that
  path is verified manually only, against a `mavenLocal` publish, for both a
  `com.android.application` and a `com.android.library` consumer.
