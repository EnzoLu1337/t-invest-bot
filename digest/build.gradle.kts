plugins {
    id("buildsrc.convention.kotlin-jvm")
}

dependencies {
    api(project(":analytics"))
    implementation(libs.jsoup)
    implementation(libs.kotlinxSerializationJson)
    implementation("org.slf4j:slf4j-api")
    implementation("org.yaml:snakeyaml")
    testRuntimeOnly("org.slf4j:slf4j-nop")
}
