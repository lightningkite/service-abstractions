plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.dokka)
    id("signing")
    alias(libs.plugins.vanniktech.maven.publish)
}

dependencies {
    api(project(path = ":sms"))

    // Ktor dependencies for HTTP client
    implementation(project(":http-client"))

    implementation(libs.pinpointsmsvoicev2)

    // OpenTelemetry for instrumentation
    compileOnly(libs.openTelemetry.api)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.testing)
    testImplementation(libs.ktor.client.core)
    testImplementation(libs.ktor.client.mock)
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
    pom { description.set("An sms implementation using AWS End User Messaging .") }
}
