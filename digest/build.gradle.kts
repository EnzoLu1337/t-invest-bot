plugins {
    id("buildsrc.convention.kotlin-jvm")
}

dependencies {
    api(project(":analytics"))
    implementation("org.slf4j:slf4j-api")
    testRuntimeOnly("org.slf4j:slf4j-nop")
}
