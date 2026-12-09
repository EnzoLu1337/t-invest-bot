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

tasks.bootJar {
    archiveFileName.set("app.jar")
}
