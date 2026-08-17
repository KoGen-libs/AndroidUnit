package com.kogen.androidunit.annotations

/**
 * Generates an abstract JUnit test base class for the annotated class: mocks every
 * interface-typed constructor dependency and constructs the instance under test from them in a
 * generated `setUp()`.
 *
 * A single annotation for every tier - AndroidUnit figures out how much more it can do purely by
 * looking at the class's own shape, since it already has to walk the type hierarchy anyway:
 *
 * - Any class at all: mocks + `setUp()`, as above.
 * - Extends `androidx.lifecycle.ViewModel` (any ViewModel): also swaps in a test
 *   `TestDispatcher` via `Dispatchers.setMain`/`resetMain`, unconditionally - regardless of
 *   [coroutineScope]'s value, since `viewModelScope` needs that to work in a test at all.
 * - Extends `com.kogen.androidarc.mvi.BaseMviViewModel<Action, State, Effect>` **directly**: the
 *   full MVI treatment on top of the above - one `@Test` per sealed subclass of `Action`
 *   (dispatching it and delegating to an abstract `verifyX` hook, with an abstract `createX()`
 *   factory generated for any variant that takes constructor parameters), and
 *   `awaitEffect()`/`assertNoEffect()` helpers for verifying `Effect`s emitted along the way.
 *   Extending it only *indirectly* (through some other abstract base class) still gets the
 *   ViewModel-tier treatment, plus a build warning explaining why the per-action tests are
 *   missing - not a compile error, since it's real, working scaffolding either way, just less of
 *   it than a direct subclass would get.
 *
 * A non-ViewModel constructor parameter whose type isn't an interface can't be auto-mocked; using
 * this on a class with one is a compile error until AndroidUnit supports an escape hatch for it.
 *
 * Placed directly on the target class in `main`. The bridge to the `test`-sourceSet codegen that
 * actually needs to happen is a resource-manifest file (`META-INF/androidunit/...`, written by a
 * KSP pass over `main`, read back by a KSP pass over `test` via a filesystem path - not classpath
 * discovery, see `AndroidUnitProcessor` for why) - see `AndroidUnitProcessor` for both sides of
 * that.
 *
 * @param coroutineScope Only relevant when the annotated class is *not* a ViewModel: set to
 * `true` if it does its own coroutine work (e.g. holds a `CoroutineScope` field) and the generated
 * test base needs the same `Dispatchers.setMain`/`resetMain` swap ViewModels always get.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class KoGenUnit(val coroutineScope: Boolean = false)
