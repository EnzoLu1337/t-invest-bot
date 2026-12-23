package buildsrc.convention

import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.logging.TestLogEvent
import java.io.File

plugins {
    kotlin("jvm")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

kotlin {
    jvmToolchain(25)
}

dependencies {
    // The Spring Boot BOM aligns versions in every module, including pure-Kotlin ones; it adds no dependencies.
    implementation(platform(libs.findLibrary("springBootDependencies").get()))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation(libs.findLibrary("kotestAssertions").get())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events(TestLogEvent.FAILED, TestLogEvent.PASSED, TestLogEvent.SKIPPED)
    }

    // Testcontainers can use Colima without requiring every developer to export
    // the same socket settings before running Gradle. Explicit Docker settings
    // still take precedence for CI and other local Docker installations.
    val colimaSocket = File(System.getProperty("user.home"), ".colima/default/docker.sock")
    inputs.property("colimaSocketPresent", colimaSocket.exists())
    val gradleDockerHost = providers.gradleProperty("docker.host").orNull
    val environmentDockerHost = providers.environmentVariable("DOCKER_HOST").orNull
    val systemDockerHost = System.getProperty("docker.host")
    val explicitDockerHost = gradleDockerHost ?: environmentDockerHost ?: systemDockerHost
    if (gradleDockerHost != null) {
        systemProperty("docker.host", gradleDockerHost)
    } else if (systemDockerHost != null && environmentDockerHost == null) {
        systemProperty("docker.host", systemDockerHost)
    } else if (explicitDockerHost == null && colimaSocket.exists()) {
        val colimaDockerHost = "unix://${colimaSocket.absolutePath}"
        systemProperty("docker.host", colimaDockerHost)
        environment("DOCKER_HOST", colimaDockerHost)
        environment("TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE", "/var/run/docker.sock")
    }
}
