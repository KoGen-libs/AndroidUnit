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

### Known limitations
- Requires an unreleased androidArc fix (`wrappedRequest`'s `dispatcher` parameter and
  `awaitIdle()`) to build - see androidArc's own CHANGELOG. Until that ships as a real release,
  this project only builds against a local `mavenLocal` build of that fix.
- Never verified on Windows, or via an Android-Studio-driven (as opposed to `gradlew`-driven)
  build.
