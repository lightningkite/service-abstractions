plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.dokka)
    alias(libs.plugins.kotlin.serialization)
    id("signing")
    alias(libs.plugins.vanniktech.maven.publish)
}

dependencies {
    implementation(libs.ksp)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.ksp.analysis)
    testImplementation(libs.ksp.common)
    testImplementation(libs.coroutines.testing)
}

kotlin {
    sourceSets.main {
        kotlin.srcDir("build/generated/ksp/main/kotlin")
    }
    sourceSets.test {
        kotlin.srcDir("build/generated/ksp/test/kotlin")
    }
}

tasks.withType<JavaCompile>().configureEach {
    this.targetCompatibility = "17"
}

mavenPublishing {
    pom { description.set("A KSP used by the databases to generate required code for conditions and modifications.") }
}
