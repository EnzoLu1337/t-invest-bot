plugins {
    id("buildsrc.convention.kotlin-jvm")
}

dependencies {
    api(project(":domain"))
    // RestClient.Builder is part of the public constructors (app passes a configured builder). No Spring context.
    api("org.springframework:spring-web")
    implementation(libs.kotlinxSerializationJson)
    implementation(libs.jsoup)

    testImplementation("org.springframework:spring-test")
}
