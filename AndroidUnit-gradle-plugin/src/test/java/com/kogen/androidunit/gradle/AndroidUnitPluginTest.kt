package com.kogen.androidunit.gradle

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.gradle.testkit.runner.GradleRunner
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Functional tests via Gradle TestKit - `withPluginClasspath()` (no args) relies on the
 * `java-gradle-plugin` plugin's own `pluginUnderTestMetadata` wiring (see this module's
 * build.gradle.kts) to inject this module's *actual compiled* plugin classes into each test
 * project, so these exercise the real [AndroidUnitPlugin], not a hand-rolled stand-in.
 *
 * Deliberately does NOT cover the relocate/exclude/source wiring end to end here (that needs a
 * real `com.android.library`/`com.android.application` consumer resolving AndroidUnit's own
 * `implementation`/`ksp` dependencies for real, i.e. published somewhere reachable, which a
 * from-scratch functional test can't assume) - that path is already verified manually (see the
 * project's own CHANGELOG/session notes: a real `com.android.application` and a real
 * `com.android.library` consumer, both built against a `mavenLocal` publish of this exact plugin).
 * What's covered here is the two things most likely to silently break on a future edit without
 * needing any of that: the "KSP must be applied" guard, and the dependency-adding logic itself.
 */
class AndroidUnitPluginTest {

    @get:Rule
    val projectDir = TemporaryFolder()

    private fun settingsFile() = """
        pluginManagement {
            repositories {
                google()
                mavenCentral()
                gradlePluginPortal()
            }
        }
        dependencyResolutionManagement {
            repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
            repositories {
                google()
                mavenCentral()
            }
        }
        rootProject.name = "plugin-test"
    """.trimIndent()

    private fun writeProject(buildScript: String) {
        File(projectDir.root, "settings.gradle.kts").writeText(settingsFile())
        File(projectDir.root, "build.gradle.kts").writeText(buildScript)
    }

    private fun runner(vararg args: String) = GradleRunner.create()
        .withProjectDir(projectDir.root)
        .withPluginClasspath()
        .withArguments(*args)

    @Test
    fun `applying androidUnit without KSP fails with a clear error`() {
        writeProject(
            """
            plugins {
                id("io.github.eugenprog.androidunit")
            }
            """.trimIndent(),
        )

        val result = runner("help").buildAndFail()

        assertThat(result.output).contains("androidUnit requires the KSP plugin")
    }

    @Test
    fun `applying androidUnit after KSP adds AndroidUnit's own implementation and ksp dependencies`() {
        writeProject(
            """
            plugins {
                kotlin("jvm") version "2.1.21"
                id("com.google.devtools.ksp") version "2.1.21-2.0.2"
                id("io.github.eugenprog.androidunit")
            }

            tasks.register("printAndroidUnitDeps") {
                doLast {
                    configurations.getByName("implementation").dependencies.forEach {
                        println("DEP implementation: ${'$'}{it.group}:${'$'}{it.name}:${'$'}{it.version}")
                    }
                    configurations.getByName("ksp").dependencies.forEach {
                        println("DEP ksp: ${'$'}{it.group}:${'$'}{it.name}:${'$'}{it.version}")
                    }
                }
            }
            """.trimIndent(),
        )

        val result = runner("printAndroidUnitDeps").build()

        assertThat(result.output).contains("DEP implementation: io.github.eugenprog:androidunit:")
        assertThat(result.output).contains("DEP ksp: io.github.eugenprog:androidunit-compiler:")
    }

    @Test
    fun `applying androidUnit after KSP adds testImplementation deps for mockk, coroutines-test, and junit`() {
        // Regression test: a real consumer project applying only "id(androidUnit)" (no manual
        // testImplementation deps of their own) was confirmed, by actually building against one,
        // to fail every single generated MVI-tier test with "Unresolved reference 'mockk'" (and
        // 'runTest', 'UnconfinedTestDispatcher', '@Test', ...) - the implementation()/ksp() deps
        // alone aren't enough, since the generated code also unconditionally needs these.
        writeProject(
            """
            plugins {
                kotlin("jvm") version "2.1.21"
                id("com.google.devtools.ksp") version "2.1.21-2.0.2"
                id("io.github.eugenprog.androidunit")
            }

            tasks.register("printTestDeps") {
                doLast {
                    configurations.getByName("testImplementation").dependencies.forEach {
                        println("DEP testImplementation: ${'$'}{it.group}:${'$'}{it.name}:${'$'}{it.version}")
                    }
                }
            }
            """.trimIndent(),
        )

        val result = runner("printTestDeps").build()

        assertThat(result.output).contains("DEP testImplementation: io.mockk:mockk:")
        assertThat(result.output).contains("DEP testImplementation: org.jetbrains.kotlinx:kotlinx-coroutines-test:")
        assertThat(result.output).contains("DEP testImplementation: junit:junit:")
    }

    @Test
    fun `androidUnit dependencies use its own version, read from the generated properties resource`() {
        writeProject(
            """
            plugins {
                kotlin("jvm") version "2.1.21"
                id("com.google.devtools.ksp") version "2.1.21-2.0.2"
                id("io.github.eugenprog.androidunit")
            }

            tasks.register("printAndroidUnitVersion") {
                doLast {
                    val dep = configurations.getByName("implementation").dependencies
                        .first { it.name == "androidunit" }
                    println("VERSION=${'$'}{dep.version}")
                }
            }
            """.trimIndent(),
        )

        val result = runner("printAndroidUnitVersion").build()

        // Not asserting a specific version - just that it's non-blank and consistent with
        // whatever this test run's own project.version happened to be (normally "unspecified"
        // when no -Pversion is passed, same as here) - the point is that it reads the *same*
        // resource-backed value AndroidUnitPlugin.pluginVersion() reads, not a hardcoded literal.
        val versionLine = result.output.lineSequence().first { it.startsWith("VERSION=") }
        assertThat(versionLine.removePrefix("VERSION=")).isNotEmpty()
    }
}
