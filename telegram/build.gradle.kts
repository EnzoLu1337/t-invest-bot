plugins {
    id("buildsrc.convention.spring-library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
    api(project(":digest"))
    api("org.springframework:spring-web")
    implementation(libs.kotlinxSerializationJson)
    implementation(libs.okhttpJvm)
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.slf4j:slf4j-api")
}
