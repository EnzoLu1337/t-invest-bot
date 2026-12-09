plugins {
    id("buildsrc.convention.spring-library")
}

dependencies {
    api(project(":domain"))
    implementation(platform(libs.springAiBom))
    implementation("org.springframework.ai:spring-ai-model")
    implementation(libs.kotlinxSerializationJson)
    implementation(libs.okhttpJvm)
    implementation("tools.jackson.core:jackson-databind")

    testImplementation(libs.kotestAssertions)
}
