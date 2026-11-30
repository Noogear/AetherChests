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
    archiveClassifier.set("full")
    exclude("com/aether/chests/loader/**")
    exclude("META-INF/maven/**")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class")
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

val generateSlimResources = tasks.register("generateSlimResources") {
    val inputYml = file("src/main/resources/paper-plugin.yml")
    val outDir = layout.buildDirectory.dir("generated/slim-resources")
    val ver = project.version.toString()
    inputs.file(inputYml)
    inputs.property("version", ver)
    outputs.dir(outDir)
    doLast {
        val targetDir = outDir.get().asFile
        targetDir.mkdirs()
        val content = inputYml.readText(Charsets.UTF_8)
            .replace("\${version}", ver)
            .replace(
                "main: com.aether.chests.AetherChestsPlugin",
                "main: com.aether.chests.AetherChestsPlugin\nloader: com.aether.chests.loader.AetherChestsLoader"
            )
        targetDir.resolve("paper-plugin.yml").writeText(content, Charsets.UTF_8)
    }
}

val slimShadowJar = tasks.register<ShadowJar>("slimShadowJar") {
    dependsOn(generateSlimResources, tasks.named("classes"))
    archiveBaseName.set("AetherChests")
    archiveClassifier.set("slim")
    from(sourceSets.main.get().output) {
        exclude("paper-plugin.yml")
    }
    from(generateSlimResources)
    configurations = listOf(project.configurations.runtimeClasspath.get())
    exclude("META-INF/maven/**")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class")
    dependencies {
        include(project(":api"))
        include(project(":core"))
        include(project(":nms:v1_21_4"))
        include(project(":nms:v1_21_6"))
        include(project(":nms:v1_21_9"))
        include(project(":nms:v26_1"))
        include(project(":nms:v26_3"))
        include(dependency("com.aether:.*"))
        exclude(dependency("org.yaml:snakeyaml"))
    }
    listOf("config", "common", "runtime", "database", "command", "hologram", "packet").forEach { pkg ->
        relocate("com.aether.$pkg", "com.aether.chests.libs.aether.$pkg")
    }
    manifest {
        attributes("Paperweight-Mappings-Namespace" to "mojang")
    }
}

tasks.named("assemble") {
    dependsOn(tasks.named("shadowJar"), slimShadowJar)
}
