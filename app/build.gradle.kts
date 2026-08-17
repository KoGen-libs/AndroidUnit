import org.jetbrains.kotlin.gradle.tasks.KotlinCompileTool

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
}

// Must match AndroidUnitProcessor's RELOCATE_STAGING_DIR constant.
val RELOCATE_STAGING_DIR = "androidunit-relocate"

android {
    namespace = "com.kogen.androidunit.demo"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.kogen.androidunit.demo"
        minSdk = 26
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":AndroidUnit"))
    implementation(libs.androidarc)
    implementation(libs.androidx.core.ktx)
    implementation(libs.coroutines)
    implementation(libs.lifecycle.viewmodel)

    ksp(project(":AndroidUnit-compiler"))

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.truth)
}

/**
 * AndroidUnitProcessor writes generated test-base classes under
 * build/generated/ksp/<variant>/kotlin/androidunit-relocate/... while processing that variant's
 * *main* compilation (the only place resolving a target class's shape - constructor, supertypes,
 * sealed Action subclasses - is ever reliable). That whole directory is auto-wired as that
 * variant's own Kotlin source input by the Kotlin/KSP Gradle integration, so this configures
 * *every* Kotlin compile task in the module, for *every* build type (not just "debug" - a first
 * cut of this only wired debug and broke `assembleRelease`, which started failing to compile the
 * moment a `@KoGenUnit` target existed at all, since kspReleaseKotlin generates into the release
 * variant's own staging folder exactly the same way):
 *
 *  - a *non*-unit-test compile task (main, androidTest, whatever) gets the staging folder EXCLUDED
 *    from its own KotlinCompileTool.excludes - a static, config-time exclusion, not a runtime file
 *    deletion (an earlier version of this deleted the staging files instead, and raced against
 *    Gradle's own input snapshotting for the main compile task). AndroidSourceSet's own java/kotlin
 *    accessors don't support .exclude() at all (tried - resolves to the unrelated
 *    Configuration.exclude instead), hence going straight to the compile task itself.
 *  - a unit-test compile task gets the matching build type's relocate Sync task's *destination*
 *    added directly as extra `.source(...)` - again going straight to the task, since
 *    AndroidSourceSet's testDebug.java.srcDirs(...) didn't actually get picked up by the compile
 *    task either (tried).
 *
 * The relocate step itself is a plain filesystem copy (via Gradle's Sync task type) - no
 * KSP/Analysis-API resolution happens there at all, which is the entire point: it replaces an
 * earlier two-pass design (write a resource manifest from `main`, read it back via a *second* KSP
 * pass over `test`) that turned out to be unreliable across separate Gradle daemon invocations -
 * see AndroidUnitProcessor's own doc comment for the full story.
 *
 * The relocate tasks are registered eagerly, right after the `android {}` block (by which point
 * AGP has already populated `android.buildTypes` with its two defaults, "debug" and "release", or
 * whatever a project customized that to) - NOT lazily from inside the `tasks.withType(...)
 * .configureEach { }` below, which Gradle disallows (registering a new task from inside another
 * task's configuration callback).
 */
val relocateTasksByVariant: Map<String, TaskProvider<Sync>> = android.buildTypes.associate { buildType ->
    val variant = buildType.name
    val variantCap = variant.replaceFirstChar { it.uppercase() }
    variant to tasks.register<Sync>("relocateAndroidUnitGenerated$variantCap") {
        dependsOn("ksp${variantCap}Kotlin")
        from(layout.buildDirectory.dir("generated/ksp/$variant/kotlin/$RELOCATE_STAGING_DIR"))
        into(layout.buildDirectory.dir("generated/androidUnitTests/$variant/kotlin"))
    }
}

tasks.withType<KotlinCompileTool>().configureEach {
    val taskName = name
    if (!taskName.startsWith("compile") || !taskName.endsWith("Kotlin") || taskName == "compileKotlin") return@configureEach

    val middle = taskName.removePrefix("compile").removeSuffix("Kotlin")
    if (middle.endsWith("UnitTest")) {
        val variant = middle.removeSuffix("UnitTest").replaceFirstChar { it.lowercase() }
        val relocate = relocateTasksByVariant[variant] ?: return@configureEach
        dependsOn(relocate)
        source(relocate.map { it.destinationDir })
    } else {
        excludes.add("**/$RELOCATE_STAGING_DIR/**")
    }
}
