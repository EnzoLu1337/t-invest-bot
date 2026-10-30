plugins {
    id("buildsrc.convention.kotlin-jvm")
}

dependencies {
    api(project(":domain"))
    // ManagedChannel appears in the public API (app creates the channel bean).
    api("io.grpc:grpc-api")
    implementation(libs.tinvestContract)
    // grpc and protobuf versions come from the Spring Boot BOM (grpc-bom, protobuf-java).
    implementation("io.grpc:grpc-netty-shaded")
    implementation("io.grpc:grpc-stub")
    implementation("io.grpc:grpc-protobuf")

    testImplementation("io.grpc:grpc-inprocess")
}
