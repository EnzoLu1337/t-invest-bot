plugins {
    `kotlin-dsl`
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    // Plugin artifacts on the buildSrc classpath are applied without versions in build scripts.
    implementation(libs.kotlinGradlePlugin)
    implementation(libs.kotlinAllopen)
    implementation(libs.kotlinNoarg)
    implementation(libs.kotlinSerializationPlugin)
    implementation(libs.springBootGradlePlugin)
}
