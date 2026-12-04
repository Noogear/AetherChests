import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.gradle.api.attributes.java.TargetJvmVersion

plugins {
    java
    id("com.gradleup.shadow")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

base {
    archivesName.set("AetherChests")
}

configurations.matching { it.name == "runtimeClasspath" || it.name == "testRuntimeClasspath" }.configureEach {
    attributes {
        attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
    }
}

tasks.named<Test>("test") {
    enabled = false
}

dependencies {
    implementation(platform(libs.aether.bom))
    implementation(project(":core"))
    implementation("com.zaxxer:HikariCP") {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    runtimeOnly(project(":nms:v1_21_4"))
    runtimeOnly(project(":nms:v1_21_6"))
    runtimeOnly(project(":nms:v1_21_9"))
    runtimeOnly(project(":nms:v26_1"))
    runtimeOnly(project(":nms:v26_3"))
}

tasks.named<ProcessResources>("processResources") {
    filteringCharset = "UTF-8"
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("paper-plugin.yml") {
        expand(props)
    }
}

extra["aetherPluginName"] = "AetherChests"
extra["aetherRelocatePrefix"] = "com.aether.chests"
extra["aetherMainClass"] = "com.aether.chests.AetherChestsPlugin"
extra["aetherLoaderClass"] = "com.aether.chests.loader.AetherChestsLoader"
extra["aetherLoaderExclude"] = "com/aether/chests/loader/**"
extra["aetherRelocatePackages"] = listOf("config", "text", "prompt", "action", "common", "loop", "runtime", "database", "command", "item", "hologram", "hook", "packet", "protection")
extra["aetherIncludeSparrow"] = false
extra["aetherSlimProjects"] = listOf(":api", ":core", ":nms:v1_21_4", ":nms:v1_21_6", ":nms:v1_21_9", ":nms:v26_1", ":nms:v26_3")
extra["aetherMojangManifest"] = true

val dualPackagingScript = listOf(
    rootProject.projectDir.resolve(".ci-aetherlib/gradle/aether-dual-packaging.gradle"),
    rootProject.projectDir.parentFile.resolve("AetherLib/gradle/aether-dual-packaging.gradle"),
    file(System.getProperty("user.home")).resolve(".m2/repository/com/aether/aether-bom/1.0.0-SNAPSHOT/aether-dual-packaging.gradle")
).firstOrNull { it.exists() }
    ?: error("Cannot locate aether-dual-packaging.gradle in .ci-aetherlib, ../AetherLib, or mavenLocal")
apply(from = dualPackagingScript)
