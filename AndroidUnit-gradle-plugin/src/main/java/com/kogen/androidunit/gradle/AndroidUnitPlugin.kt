package com.kogen.androidunit.gradle

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.tasks.KotlinCompileTool
import java.util.Properties

private const val KSP_PLUGIN_ID = "com.google.devtools.ksp"
private const val ANDROID_APPLICATION_PLUGIN_ID = "com.android.application"
private const val ANDROID_LIBRARY_PLUGIN_ID = "com.android.library"

/**
 * Must match [com.kogen.androidunit.RELOCATE_STAGING_DIR] in AndroidUnit-compiler exactly - a
 * different module, so not directly importable; that constant's own doc comment explains what it
 * is (the subfolder AndroidUnitProcessor stages its generated files under, inside KSP's own
 * output for `main`).
 */
private const val RELOCATE_STAGING_DIR = "androidunit-relocate"

/**
 * Adds this library's own runtime/compiler dependencies (at this plugin's own published version),
 * and wires the Gradle-side mechanism that gets AndroidUnitProcessor's generated test-base classes
 * - staged under `main`'s own KSP output, since that's the only place resolving a `@KoGenUnit`
 * target's shape is ever reliable (see AndroidUnitProcessor's doc comment) - actually compiled as
 * part of the matching unit-test source set instead. Before this plugin existed, a consumer had to
 * copy that whole relocate/exclude/source wiring by hand into their own build.gradle.kts (see
 * AndroidUnit's own demo app/build.gradle.kts, which still does exactly that, for reference); this
 * plugin exists so applying `id("io.github.eugenprog.androidunit")` is enough on its own.
 *
 * Deliberately does *not* apply [KSP_PLUGIN_ID] itself - mirrors koGenDi-gradle-plugin's
 * `KoGenDiPlugin`: KSP's version is tied tightly to the consuming project's own Kotlin version,
 * and bundling one here would risk a silent version mismatch. The consumer applies KSP themselves
 * and this plugin just requires it to already be present, erroring plainly if it isn't.
 */
abstract class AndroidUnitPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.extensions.create("androidUnit", AndroidUnitExtension::class.java)

        // Added as soon as KSP is applied (via withPlugin), not deferred to afterEvaluate - see
        // KoGenDiPlugin's own doc comment for why that timing matters on Android: a "ksp"
        // dependency added too late can miss kspDebug/kspRelease deciding whether there's
        // anything to process, and no kspDebugKotlin task gets created at all.
        target.pluginManager.withPlugin(KSP_PLUGIN_ID) {
            val properties = versionProperties()
            val version = properties.requireProperty("version")
            target.dependencies.add("implementation", "io.github.eugenprog:androidunit:$version")
            target.dependencies.add("ksp", "io.github.eugenprog:androidunit-compiler:$version")

            // Every generated MVI-tier test unconditionally references mockk()/runTest()/
            // UnconfinedTestDispatcher()/@Test - a consumer project without these on its own test
            // classpath was confirmed (by actually building against one) to fail with "Unresolved
            // reference 'mockk'" etc. across every generated file. "Applying the plugin is enough"
            // has to include these, not just the implementation()/ksp() deps above.
            target.dependencies.add("testImplementation", "io.mockk:mockk:${properties.requireProperty("mockkVersion")}")
            target.dependencies.add(
                "testImplementation",
                "org.jetbrains.kotlinx:kotlinx-coroutines-test:${properties.requireProperty("coroutinesVersion")}",
            )
            target.dependencies.add("testImplementation", "junit:junit:${properties.requireProperty("junitVersion")}")
        }

        target.afterEvaluate {
            if (!target.plugins.hasPlugin(KSP_PLUGIN_ID)) {
                throw GradleException(
                    "androidUnit requires the KSP plugin. Apply '$KSP_PLUGIN_ID' " +
                        "(a version matching your project's Kotlin version) before applying androidUnit.",
                )
            }
        }

        // Both application and library modules get the same relocate wiring - nothing about it is
        // application-specific, it only depends on android.buildTypes and the standard
        // compile<Variant>[UnitTest]Kotlin task-naming convention, which AGP applies identically
        // to both plugin kinds.
        target.pluginManager.withPlugin(ANDROID_APPLICATION_PLUGIN_ID) { wireRelocate(target) }
        target.pluginManager.withPlugin(ANDROID_LIBRARY_PLUGIN_ID) { wireRelocate(target) }
    }

    /**
     * Ports the exact mechanism documented in AndroidUnit's own demo app/build.gradle.kts - see
     * that file's doc comment for the full "why" (staging-folder exclusion vs. runtime deletion,
     * generalizing across every build type instead of hardcoding "debug", etc.). This is a direct
     * port, not a redesign.
     */
    private fun wireRelocate(target: Project) {
        val android = target.extensions.getByType(CommonExtension::class.java)

        // Explicit Action<T> (rather than a trailing lambda) and an explicit lambda parameter
        // (rather than an implicit `this` receiver) throughout this method - a trailing lambda
        // here is ambiguous between TaskContainer's Action<T> overload and its Object... vararg
        // "constructor args" overload, and was observed to silently resolve to the latter, which
        // cascaded into unrelated "unresolved reference" errors on unrelated code below it.
        val relocateTasksByVariant: Map<String, TaskProvider<Sync>> = android.buildTypes.associate { buildType ->
            val variant = buildType.name
            val variantCap = variant.replaceFirstChar { it.uppercase() }
            val configureSync = Action<Sync> { sync ->
                sync.dependsOn("ksp${variantCap}Kotlin")
                sync.from(target.layout.buildDirectory.dir("generated/ksp/$variant/kotlin/$RELOCATE_STAGING_DIR"))
                sync.into(target.layout.buildDirectory.dir("generated/androidUnitTests/$variant/kotlin"))
            }
            variant to target.tasks.register("relocateAndroidUnitGenerated$variantCap", Sync::class.java, configureSync)
        }

        target.tasks.withType(KotlinCompileTool::class.java).configureEach { task ->
            val taskName = task.name
            if (!taskName.startsWith("compile") || !taskName.endsWith("Kotlin") || taskName == "compileKotlin") {
                return@configureEach
            }

            val middle = taskName.removePrefix("compile").removeSuffix("Kotlin")
            if (middle.endsWith("UnitTest")) {
                val variant = middle.removeSuffix("UnitTest").replaceFirstChar { it.lowercase() }
                val relocate = relocateTasksByVariant[variant] ?: return@configureEach
                task.dependsOn(relocate)
                task.source(relocate.map { it.destinationDir })
            } else {
                task.excludes.add("**/$RELOCATE_STAGING_DIR/**")
            }
        }
    }

    /**
     * This plugin's own published version, plus the mockk/coroutines-test/junit versions it was
     * tested against, all read from a resource generated at build time (see
     * `writeVersionProperties` in this module's build.gradle.kts) - the version is used to pull in
     * the matching runtime/compiler versions (all three are always released together under the
     * same version number), the rest to add the testImplementation deps generated tests need.
     */
    private fun versionProperties(): Properties {
        val resource = javaClass.classLoader
            .getResourceAsStream("androidunit-plugin-version.properties")
            ?: throw GradleException(
                "androidUnit: couldn't find its own version-properties resource - this indicates " +
                    "a broken build of the plugin itself, not a problem with your project.",
            )
        return resource.use { stream -> Properties().apply { load(stream) } }
    }

    private fun Properties.requireProperty(name: String): String =
        getProperty(name) ?: throw GradleException("androidUnit: version-properties resource has no '$name' entry.")
}
