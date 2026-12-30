plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

val mochyPath = providers.gradleProperty("mochyDir").orNull
    ?: providers.environmentVariable("MOCHY_DIR").orNull
    ?: "../clients-latest/Mochy-Music"
val mochyDir = rootProject.file(mochyPath)
require(mochyDir.resolve("modules/api/src/main/kotlin").isDirectory) {
    "Mochy checkout not found at $mochyDir. Pass -PmochyDir=/path/to/Mochy-Music or set MOCHY_DIR."
}

kotlin {
    jvmToolchain(21)
}

sourceSets {
    named("main") {
        java.srcDir(mochyDir.resolve("modules/api/src/main/java"))
        kotlin.srcDir(mochyDir.resolve("modules/api/src/main/kotlin"))
    }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
}
