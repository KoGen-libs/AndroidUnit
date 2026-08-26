plugins {
    `java-gradle-plugin`
    alias(libs.plugins.kotlin.jvm)
    id("maven-publish")
    id("signing")
    alias(libs.plugins.gradle.plugin.publish)
}

group = project.properties["GROUP"].toString()

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
    withJavadocJar()
}

kotlin {
    jvmToolchain(17)
}

gradlePlugin {
    website.set("https://github.com/KoGen-libs/AndroidUnit")
    vcsUrl.set("https://github.com/KoGen-libs/AndroidUnit")
    plugins {
        create("androidUnit") {
            id = "io.github.eugenprog.androidunit"
            displayName = "AndroidUnit"
            // TODO once the real logic is defined: describe what the typed DSL actually
            // configures (mirrors koGenDi-gradle-plugin's role for KoGen DI).
            description = "Typed Gradle DSL for the AndroidUnit KSP compiler - skeleton stage."
            implementationClass = "com.kogen.androidunit.gradle.AndroidUnitPlugin"
            tags = listOf("android", "testing", "ksp", "codegen")
        }
    }
}

// The plugin needs to know its own published version at runtime, to add matching
// implementation()/ksp() dependencies on the rest of the library. A generated resource, rather
// than reading the jar manifest, since Gradle doesn't stamp Implementation-Version into the
// manifest by default and this avoids relying on that. (Same approach as koGenDi-gradle-plugin.)
//
// Also carries the exact mockk/coroutines-test/junit versions this AndroidUnit build was tested
// against - the plugin adds these as testImplementation too (see AndroidUnitPlugin), since every
// generated MVI-tier test unconditionally references mockk()/runTest()/UnconfinedTestDispatcher()/
// @Test regardless of whether the consumer's own project happens to already have them. A real
// consumer project without its own mockk/coroutines-test on the test classpath was confirmed (by
// actually building against one) to fail with "Unresolved reference 'mockk'" etc. across every
// generated test file - "applying the plugin is enough" isn't true without this.
val versionPropertiesDir = layout.buildDirectory.dir("generated/version-properties")
val writeVersionProperties = tasks.register("writeVersionProperties") {
    val outputDir = versionPropertiesDir
    val versionValue = project.version.toString()
    val mockkVersion = libs.versions.mockk.get()
    val coroutinesVersion = libs.versions.coroutines.get()
    val junitVersion = libs.versions.junit.get()
    inputs.property("version", versionValue)
    inputs.property("mockkVersion", mockkVersion)
    inputs.property("coroutinesVersion", coroutinesVersion)
    inputs.property("junitVersion", junitVersion)
    outputs.dir(outputDir)
    doLast {
        outputDir.get().asFile.apply {
            mkdirs()
            resolve("androidunit-plugin-version.properties").writeText(
                "version=$versionValue\n" +
                    "mockkVersion=$mockkVersion\n" +
                    "coroutinesVersion=$coroutinesVersion\n" +
                    "junitVersion=$junitVersion\n",
            )
        }
    }
}

sourceSets.main {
    resources.srcDir(versionPropertiesDir)
}

tasks.named("processResources") {
    dependsOn(writeVersionProperties)
}
tasks.named("sourcesJar") {
    dependsOn(writeVersionProperties)
}

dependencies {
    // compileOnly, deliberately: at runtime this must be whatever KSP Gradle plugin version the
    // *consumer* applied themselves (matching their own Kotlin version) - bundling one here would
    // risk silently conflicting with it.
    compileOnly(libs.symbol.processing.gradle.plugin)
    // Only for the KotlinCompileTool task type (source()/excludes) - same "must match consumer's
    // own version" reasoning as the KSP plugin above.
    compileOnly(libs.kotlin.gradle.plugin)
    // Only for the CommonExtension DSL interface (android.buildTypes). Deliberately the
    // interface-only "gradle-api" artifact, not "gradle" itself, and deliberately
    // com.android.build.api.dsl.CommonExtension, not the legacy com.android.build.gradle.BaseExtension
    // class - AGP 9.x's real extension instance is a dynamically decorated proxy of the DSL
    // *interfaces* that does not extend BaseExtension at all; casting it to BaseExtension is
    // exactly the "LibraryExtensionImpl$AgpDecorated_Decorated cannot be cast to BaseExtension"
    // crash hit earlier (in a different context) while investigating AGP 9.2.1 compatibility.
    compileOnly("com.android.tools.build:gradle-api:${libs.versions.agp.get()}")

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(gradleTestKit())
    // Real KSP + Kotlin Gradle plugins on the *test* classpath only, so tests can apply them for
    // real via ProjectBuilder instead of faking the integration - kept off the plugin's own
    // compileOnly/runtime classpath deliberately.
    testImplementation(libs.symbol.processing.gradle.plugin)
    testImplementation(libs.kotlin.gradle.plugin)
    testImplementation("com.android.tools.build:gradle:${libs.versions.agp.get()}")

    constraints {
        implementation("org.apache.commons:commons-compress:1.26.2") {
            because("JReleaser requires this version to avoid a conflict")
        }
    }
}

afterEvaluate {
    publishing.publications.named<MavenPublication>("pluginMaven") {
        artifactId = "androidunit-gradle-plugin"
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("AndroidUnit Gradle Plugin")
            description.set("Typed Gradle DSL for the AndroidUnit KSP compiler")
            url.set("https://github.com/KoGen-libs/AndroidUnit")

            licenses {
                license {
                    name.set("The Apache License, Version 2.0")
                    url.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
                }
            }

            developers {
                developer {
                    id.set("EugenProg")
                    name.set("Eugen Kopp")
                    email.set("Eugen.kopp.kz@gmail.com")
                }
            }

            scm {
                connection.set("scm:git:git://github.com/KoGen-libs/AndroidUnit.git")
                developerConnection.set("scm:git:ssh://github.com:KoGen-libs/AndroidUnit.git")
                url.set("https://github.com/KoGen-libs/AndroidUnit/tree/master")
            }
        }
    }
    repositories {
        maven {
            setUrl(layout.buildDirectory.dir("staging-deploy"))
        }
    }
}

val signingKey = System.getenv("JRELEASER_GPG_SECRET_KEY")
val signingPassword = System.getenv("JRELEASER_GPG_PASSPHRASE")
if (!signingKey.isNullOrBlank() && !signingPassword.isNullOrBlank()) {
    signing {
        useInMemoryPgpKeys(signingKey, signingPassword)
        sign(publishing.publications)
    }
}
