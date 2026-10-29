plugins {
    id("buildsrc.convention.spring-library")
    kotlin("plugin.jpa")
    id("org.jetbrains.kotlin.plugin.serialization")
    `java-test-fixtures`
}

allOpen {
    annotation("jakarta.persistence.Entity")
}

dependencies {
    api(project(":domain"))
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-liquibase")
    implementation(libs.kotlinxSerializationJson)
    implementation("com.fasterxml.jackson.core:jackson-databind")
    runtimeOnly("org.postgresql:postgresql")

    testFixturesImplementation(platform(libs.springBootDependencies))
    testFixturesImplementation("org.springframework.boot:spring-boot-test")
    testFixturesImplementation("org.springframework.boot:spring-boot-testcontainers")
    testFixturesApi("org.testcontainers:testcontainers-postgresql")

    testImplementation("org.springframework.boot:spring-boot-testcontainers")
}
