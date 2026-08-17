plugins {
    id("java-library")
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

sourceSets.main {
    java.srcDirs("src/main/kotlin")
}

dependencies {
    implementation(project(":AndroidUnit-common"))
    implementation(libs.symbol.processing.api)
    implementation(libs.kotlinpoet)
    implementation(libs.kotlinpoet.ksp)

    constraints {
        implementation("org.apache.commons:commons-compress:1.26.2") {
            because("JReleaser requires this version to avoid a conflict")
        }
    }

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.mockito.core)
    testImplementation(libs.kctfork.core)
    testImplementation(libs.kctfork.ksp)
    // Not used directly by this module's own test code - these are what the *generated* test
    // sources kctfork compiles as part of each test case reference (mockk(), Dispatchers.setMain,
    // TestDispatcher, ...). Needed for kspWithCompilation's real second pass to succeed.
    testImplementation(libs.mockk)
    testImplementation(libs.coroutines.test)
}

publishing {
    publications {
        create<MavenPublication>("release") {
            from(components["java"])

            groupId = properties["GROUP"].toString()
            artifactId = "androidunit-compiler"

            pom {
                name.set("AndroidUnit Compiler")
                description.set("KSP annotation processor for AndroidUnit")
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
    }
    repositories {
        maven {
            setUrl(layout.buildDirectory.dir("staging-deploy"))
        }
    }
}

val signingKey: String? = System.getenv("JRELEASER_GPG_SECRET_KEY")
val signingPassword: String? = System.getenv("JRELEASER_GPG_PASSPHRASE")
if (!signingKey.isNullOrBlank() && !signingPassword.isNullOrBlank()) {
    signing {
        useInMemoryPgpKeys(signingKey, signingPassword)
        sign(publishing.publications["release"])
    }
}

tasks.withType<PublishToMavenRepository>().configureEach {
    dependsOn(tasks.test)
}
tasks.withType<PublishToMavenLocal>().configureEach {
    dependsOn(tasks.test)
}
