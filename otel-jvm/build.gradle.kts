plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.dokka)
    alias(libs.plugins.kotlin.serialization)
    id("signing")
    alias(libs.plugins.vanniktech.maven.publish)
}

dependencies {
    api(project(path = ":basis"))
    api(libs.openTelemetry.api)
    api(libs.openTelemetry.kotlin)
    api(libs.openTelemetry.exporter.logging)
    api(libs.openTelemetry.exporter.otlp)
    api(libs.openTelemetry.instrumentation.logback)
    api(libs.logBackClassic)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.testing)
    testImplementation(libs.openTelemetry.sdk)
    testImplementation(libs.openTelemetry.sdk.testing)
    testImplementation(project(path = ":test"))
}

kotlin {
    compilerOptions {
        optIn.add("kotlin.time.ExperimentalTime")
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
    }
    explicitApi()
}

tasks.withType<JavaCompile>().configureEach {
    this.targetCompatibility = "17"
}

mavenPublishing {
    pom { description.set("An set of open telemetry tools.") }
}
