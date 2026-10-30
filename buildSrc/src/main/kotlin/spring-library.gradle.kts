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
    // Spring Data and Boot configuration binding need kotlin-reflect at runtime; tests pull it transitively,
    // so only the boot jar fails without it.
    implementation(kotlin("reflect"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
