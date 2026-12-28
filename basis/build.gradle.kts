import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.dokka)
    id("signing")
    alias(libs.plugins.vanniktech.maven.publish)
}

kotlin {
    compilerOptions {
        optIn.add("kotlin.time.ExperimentalTime")
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
    }
    targets.configureEach {
        compilations.configureEach {
            compileTaskProvider.get().compilerOptions {
                freeCompilerArgs.add("-Xexpect-actual-classes")
            }
        }
    }
    explicitApi()
    applyDefaultHierarchyTemplate()
    android {
        namespace = "com.lightningkite.services.basis"
        compileSdk = 37
        minSdk = 21
        enableCoreLibraryDesugaring = true
        withHostTest {}
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_1_8)
        }
    }

    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_1_8)
        }
    }
    js { browser() }

    iosX64()
    iosArm64()
    iosSimulatorArm64()
    macosArm64()

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                api(libs.kotlinx.serialization.json)
                api(libs.kotlinx.datetime)
                api(libs.coroutines.core)
                api(libs.kotlin.logging)
                api(project(path = ":data"))
                api(project(path = ":kfile"))
                api(project(path = ":telemetry-shared"))
            }
        }
        val commonTest = getByName("commonTest") {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.coroutines.testing)
            }
        }
        val notJvmMain = create("notJvmMain") {
            dependsOn(commonMain)
        }
        val nativeMain = getByName("nativeMain") { dependsOn(notJvmMain) }
        val jsMain = getByName("jsMain") { dependsOn(notJvmMain) }
        val androidMain = getByName("androidMain") { dependsOn(notJvmMain) }

        val jvmTest = getByName("jvmTest") {
            dependencies {
                // basis is below :test in the dependency graph, so it can't reuse :test's logging
                // binding. Provide one directly so kotlin-logging has an slf4j backend at test runtime.
                implementation(libs.slf4j.simple)
            }
        }
        // kotlin-logging on Android also defaults to slf4j, without depending on it.
        getByName("androidHostTest") {
            dependencies {
                implementation(libs.slf4j.simple)
            }
        }
    }
}

dependencies {
    coreLibraryDesugaring(libs.androidDesugaring)
}

mavenPublishing {
    pom { description.set("The foundation module for all other Service Abstractions") }
}
