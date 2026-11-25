plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.dokka)
    id("signing")
    alias(libs.plugins.vanniktech.maven.publish)
}

dependencies {
    api(project(path = ":files"))
    api(project(path = ":http-client"))
    api(project(path = ":aws-client"))
    testImplementation(project(path = ":files-test"))

    // Exclude S3's bundled default HTTP clients; the shared client pair comes from :aws-client.
    fun ModuleDependency.excludeDefaultHttpClients() {
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
        exclude(group = "software.amazon.awssdk", module = "apache-client")
    }
    api(libs.aws.s3) { excludeDefaultHttpClients() }
    implementation(libs.coroutines.reactive)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.testing)
    testImplementation(libs.ktor.client.mock)
    // Only to cross-check CloudFrontUrlSigner against the SDK's own signer.
    testImplementation(libs.aws.cloudfront) { excludeDefaultHttpClients() }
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
    pom { description.set("A PublicFileSystem implementation using AWS S3.") }
}
