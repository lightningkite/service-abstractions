plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.dokka)
    alias(libs.plugins.kotlin.serialization)
    id("signing")
    alias(libs.plugins.vanniktech.maven.publish)
}

dependencies {
    api(project(path = ":database"))
    api(project(path = ":database-mapformat"))
    api(libs.exposed.core)
    api(libs.exposed.javaTime)
    api(libs.exposed.jdbc)
    api(libs.exposed.migrationJdbc)
    api(libs.postgresql)
    api(libs.hikariCP)

    testImplementation(project(path = ":database-test"))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.embedded.postgres)
    testImplementation(libs.testContainers)
    testImplementation(libs.testContainers.postgresql)
    testImplementation(libs.testContainers.junit)
    testImplementation(libs.coroutines.testing)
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
    pom { description.set("A database implementation using Postgresql.") }
}
