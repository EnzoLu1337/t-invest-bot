plugins {
    id("buildsrc.convention.spring-app")
}

dependencies {
    implementation(project(":storage"))
    implementation(project(":broker-tinvest"))
    implementation(project(":market-data"))
    implementation(project(":telegram"))
    implementation(project(":llm"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    testImplementation(testFixtures(project(":storage")))
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
}

// Never inherit opt-in live issue lookups from a developer shell in Spring tests.
tasks.test {
    environment("RATINGS_ENABLED", "false")
    environment("INVEST_RATINGS_ENABLED", "false")
}

tasks.bootJar {
    archiveFileName.set("app.jar")
}
