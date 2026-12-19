dependencyResolutionManagement {
    @Suppress("UnstableApiUsage")
    repositories {
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "invest"

include(":domain")
include(":analytics")
include(":storage")
include(":broker-tinvest")
include(":market-data")
include(":digest")
include(":telegram")
include(":llm")
include(":app")
include(":assistant")
