plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.jreleaser)
    id("maven-publish")
    id("signing")
}

group = project.properties["GROUP"].toString()

android {
    namespace = "com.kogen.androidunit.runtime"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
}

dependencies {
    api(project(":AndroidUnit-common"))

    testImplementation(libs.junit)
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])

                groupId = properties["GROUP"].toString()
                artifactId = "androidunit"

                pom {
                    name.set("AndroidUnit")
                    description.set("TODO - description pending (skeleton stage)")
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
        dependsOn(tasks.named("test"))
    }
    tasks.withType<PublishToMavenLocal>().configureEach {
        dependsOn(tasks.named("test"))
    }
}
