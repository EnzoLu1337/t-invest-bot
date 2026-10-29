package buildsrc.convention

plugins {
    id("buildsrc.convention.kotlin-jvm")
    kotlin("plugin.spring")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
    }
}

dependencies {
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
