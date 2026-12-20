plugins {
    id("buildsrc.convention.spring-app")
}

dependencies {
    implementation(project(":storage"))
    implementation(project(":broker-tinvest"))
    implementation(project(":market-data"))
    implementation(project(":telegram"))
    implementation(project(":llm"))
    implementation(project(":assistant"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    testImplementation(testFixtures(project(":storage")))
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
}

// Never inherit opt-in live lookups from a developer shell in Spring tests.
tasks.test {
    // Forward the explicit opt-in to the test worker. Other shell overrides remain blocked below.
    environment("RUN_BOOT_JAR_SMOKE", providers.environmentVariable("RUN_BOOT_JAR_SMOKE").orNull ?: "false")
    environment("INVEST_FINANCIALS_CRON", "-")
    environment("DIGEST_TEST_ENABLED", "false")
    environment("DIGEST_RESEARCH_ENABLED", "false")
    environment("INVEST_DIGEST_RESEARCHENABLED", "false")
    environment("INVEST_DIGEST_RESEARCH_ENABLED", "false")
    environment("ASSISTANT_OMNIROUTE_ENABLED", "false")
    environment("INVEST_DIGEST_OMNIROUTE_ASSISTANTENABLED", "false")
    environment("INVEST_DIGEST_OMNIROUTE_ASSISTANT_ENABLED", "false")
    environment("IDEAS_OMNIROUTE_ENABLED", "false")
    environment("INVEST_DIGEST_OMNIROUTE_IDEASENABLED", "false")
    environment("INVEST_DIGEST_OMNIROUTE_IDEAS_ENABLED", "false")
    environment("RATINGS_ENABLED", "false")
    environment("INVEST_RATINGS_ENABLED", "false")
    environment("CORPORATE_EVENTS_ENABLED", "false")
    environment("INVEST_CORPORATE_EVENTS_ENABLED", "false")
    environment("INVEST_CORPORATEEVENTS_ENABLED", "false")
    // Spring application JSON takes precedence over ordinary environment variables.
    environment.remove("SPRING_APPLICATION_JSON")
}

tasks.bootJar {
    archiveFileName.set("app.jar")
}
