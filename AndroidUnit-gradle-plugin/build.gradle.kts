plugins {
    `java-gradle-plugin`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.jreleaser)
    id("maven-publish")
    id("signing")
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
    plugins {
        create("androidUnit") {
            id = "io.github.eugenprog.androidunit"
            displayName = "AndroidUnit"
            // TODO once the real logic is defined: describe what the typed DSL actually
            // configures (mirrors koGenDi-gradle-plugin's role for KoGen DI).
            description = "Typed Gradle DSL for the AndroidUnit KSP compiler - skeleton stage."
            implementationClass = "com.kogen.androidunit.gradle.AndroidUnitPlugin"
        }
    }
}

// The plugin needs to know its own published version at runtime, to add matching
// implementation()/ksp() dependencies on the rest of the library. A generated resource, rather
// than reading the jar manifest, since Gradle doesn't stamp Implementation-Version into the
// manifest by default and this avoids relying on that. (Same approach as koGenDi-gradle-plugin.)
val versionPropertiesDir = layout.buildDirectory.dir("generated/version-properties")
val writeVersionProperties = tasks.register("writeVersionProperties") {
    val outputDir = versionPropertiesDir
    val versionValue = project.version.toString()
    inputs.property("version", versionValue)
    outputs.dir(outputDir)
    doLast {
        outputDir.get().asFile.apply {
            mkdirs()
            resolve("androidunit-plugin-version.properties").writeText("version=$versionValue")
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
