plugins {
    kotlin("jvm")
}

val mochyPath = providers.gradleProperty("mochyDir").orNull
    ?: providers.environmentVariable("MOCHY_DIR").orNull
    ?: "../clients-latest/Mochy-Music"
val mochyDir = rootProject.file(mochyPath)
require(mochyDir.resolve("modules/bridge/src/main/kotlin").isDirectory) {
    "Mochy checkout not found at $mochyDir. Pass -PmochyDir=/path/to/Mochy-Music or set MOCHY_DIR."
}

kotlin {
    jvmToolchain(21)
}

sourceSets {
    named("main") {
        kotlin.srcDir(mochyDir.resolve("modules/bridge/src/main/kotlin"))
    }
}

dependencies {
    api(project(":mochy-api"))
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}
