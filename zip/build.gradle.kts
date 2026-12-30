import groovy.json.JsonSlurper
import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
}

// single source of truth for versionName so manifest.json and module.apk never drift
val moduleManifestFile = layout.projectDirectory.file("src/main/module/manifest.json").asFile
@Suppress("UNCHECKED_CAST")
val moduleManifest = JsonSlurper().parse(moduleManifestFile) as Map<String, Any?>
val manifestId = (moduleManifest["id"] as? String).orEmpty()
val manifestVersion = (moduleManifest["version"] as? String).orEmpty()
val manifestResources = (moduleManifest["resources"] as? List<*>).orEmpty().mapNotNull { it as? String }
val manifestDomains = (moduleManifest["domains"] as? List<*>).orEmpty().mapNotNull { it as? String }
val moduleVersionCode = providers.gradleProperty("moduleVersionCode").getOrElse("5").toInt()

val signingPropsFile = rootProject.file("../signing/keystore.properties").canonicalFile
val signingProps = Properties().apply {
    if (signingPropsFile.isFile) {
        signingPropsFile.inputStream().use { input -> load(input) }
    }
}

fun signingValue(propKey: String, envKey: String): String? =
    signingProps.getProperty(propKey)?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }

fun resolveKeystoreFile(raw: String): File {
    val asIs = File(raw)
    if (asIs.isAbsolute && asIs.isFile) return asIs
    val nextToProps = signingPropsFile.parentFile?.resolve(raw)?.canonicalFile
    if (nextToProps != null && nextToProps.isFile) return nextToProps
    val fromRepo = rootProject.file("../$raw").canonicalFile
    if (fromRepo.isFile) return fromRepo
    return asIs
}

val releaseStoreFile = signingValue("storeFile", "SEREIN_MOCHY_KEYSTORE_FILE")
    ?.let(::resolveKeystoreFile)
    ?.takeIf { it.isFile }
val releaseStorePassword = signingValue("storePassword", "SEREIN_MOCHY_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "SEREIN_MOCHY_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "SEREIN_MOCHY_KEY_PASSWORD")
val hasReleaseSigning = releaseStoreFile != null &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

android {
    namespace = "dev.gaury.serein.mochy"
    compileSdk = 35
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "dev.gaury.serein.mochy"
        minSdk = 26
        targetSdk = 35
        versionCode = moduleVersionCode
        versionName = manifestVersion
        multiDexEnabled = false
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("gaury") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
            isShrinkResources = false
        }
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("gaury")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module",
                "META-INF/versions/**",
            )
        }
    }
}

dependencies {
    implementation(project(":module"))
    implementation(project(":mochy-bridge"))
}

val validateModuleManifest by tasks.registering {
    group = "verification"
    description = "Checks manifest.json against Mochy's code-module rules."
    inputs.file(moduleManifestFile)
    doLast {
        require(manifestId == "serein") { "Expected manifest id 'serein', got '$manifestId'" }
        require(manifestVersion.isNotBlank()) { "manifest.json version must not be blank" }
        require(manifestResources.containsAll(listOf("search", "stream"))) {
            "manifest.json resources must include 'search' and 'stream' for AudioSource modules"
        }
        require(manifestDomains.isNotEmpty() && manifestDomains.size <= 64) {
            "manifest.json domains must contain 1..64 exact hostnames (found ${manifestDomains.size})"
        }
        require(manifestDomains.distinct().size == manifestDomains.size) {
            "manifest.json domains contains duplicates"
        }
        val moduleSource = rootProject.file("module/src/main/kotlin/dev/gaury/serein/mochy/SereinModule.kt").readText()
        val versionMatch = Regex("""const val ModuleVersion\s*=\s*"([^"]+)"""").find(moduleSource)
        require(versionMatch?.groupValues?.get(1) == manifestVersion) {
            "SereinModule.ModuleVersion (${versionMatch?.groupValues?.get(1)}) does not match manifest.json ($manifestVersion)"
        }
        val hostPattern = Regex("""^[a-z0-9.-]+$""")
        for (host in manifestDomains) {
            require(hostPattern.matches(host) && !host.startsWith(".") && !host.endsWith(".")) {
                "Invalid domain allowlist entry: '$host'"
            }
        }
    }
}

tasks.named("check") {
    dependsOn(validateModuleManifest)
}

fun registerModuleZip(taskName: String, assembleTask: String, apkDir: String, outputName: String) {
    tasks.register<Zip>(taskName) {
        group = "distribution"
        description = "Packages $outputName with manifest.json, artwork, and module.apk"
        dependsOn(validateModuleManifest, assembleTask)
        archiveFileName.set(outputName)
        destinationDirectory.set(layout.buildDirectory.dir("outputs/module"))
        from(layout.projectDirectory.dir("src/main/module"))
        from(layout.buildDirectory.dir("outputs/apk/$apkDir")) {
            include("*.apk")
            rename { "module.apk" }
        }
    }
}

registerModuleZip("moduleZipDebug", "assembleDebug", "debug", "serein-debug.mochyymodule.zip")
registerModuleZip("moduleZipRelease", "assembleRelease", "release", "serein.mochyymodule.zip")
