plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.dokka)
    alias(libs.plugins.kotlin.serialization)
    id("signing")
    alias(libs.plugins.vanniktech.maven.publish)
}

dependencies {
    api(project(path = ":cache"))
    implementation(libs.lettuce)
    implementation(libs.coroutines.reactive)

    testImplementation(libs.embedded.redis)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.testing)
    testImplementation(project(":cache-test"))
    // Telemetry tests construct OtelMetricsBackend and need the OTel SDK test harness.
    testImplementation(project(":otel-jvm"))
    testImplementation(libs.openTelemetry.sdk)
    testImplementation(libs.openTelemetry.sdk.testing)
}

kotlin {
    compilerOptions {
        optIn.add("kotlin.time.ExperimentalTime")
    }
    explicitApi()
}

tasks.withType<JavaCompile>().configureEach {
    this.targetCompatibility = "17"
}

mavenPublishing {
    pom { description.set("An cache implementation using Redis.") }
}
