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
    implementation(project(":core"))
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

tasks.named<Jar>("jar") {
    archiveBaseName.set("AetherChests")
    archiveClassifier.set("plain")
}

tasks.named<ShadowJar>("shadowJar") {
    archiveBaseName.set("AetherChests")
    archiveClassifier.set("")
    dependencies {
        exclude(dependency("org.yaml:snakeyaml"))
    }
    relocate("com.zaxxer.hikari", "com.aether.chests.libs.hikari")
    listOf("config", "common", "runtime", "database", "command", "hologram", "packet").forEach { pkg ->
        relocate("com.aether.$pkg", "com.aether.chests.libs.aether.$pkg")
    }
    manifest {
        attributes("Paperweight-Mappings-Namespace" to "mojang")
    }
}

tasks.named("assemble") {
    dependsOn(tasks.named("shadowJar"))
}
