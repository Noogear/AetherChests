import io.papermc.paperweight.userdev.ReobfArtifactConfiguration

plugins {
    `java-library`
    id("io.papermc.paperweight.userdev")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

paperweight.reobfArtifactConfiguration = ReobfArtifactConfiguration.MOJANG_PRODUCTION
tasks.named("reobfJar") { enabled = false }

dependencies {
    paperweight.paperDevBundle(libs.versions.paper.get())
    api(project(":api"))
    api(platform(libs.aether.bom))
    api(libs.aether.runtime)
    implementation(libs.aether.config.core)
    implementation(libs.aether.config.yaml)
    implementation(libs.aether.config.paper)
    implementation(libs.aether.common)
    implementation(libs.aether.loop)
    implementation(libs.aether.database)
    annotationProcessor("com.aether:aether-database-apt:${libs.versions.aetherLib.get()}")
    implementation(libs.aether.command)
    implementation(libs.aether.item)
    implementation(libs.aether.hologram)
    implementation(libs.aether.hook)
    implementation(libs.aether.protection)

    compileOnly(libs.aether.economy)
    testImplementation(libs.aether.economy)
    compileOnly("net.momirealms:craft-engine-core:26.10") {
        isTransitive = false
    }
    compileOnly("net.momirealms:craft-engine-bukkit:26.10") {
        isTransitive = false
    }
    compileOnly(libs.packetevents.spigot)
    compileOnly(libs.caffeine)

    testImplementation(libs.paper.api)
    testImplementation(libs.caffeine)
    testImplementation("org.mockito:mockito-core:5.23.0")
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

sourceSets {
    test {
        resources {
            srcDir(rootProject.file("plugin/src/main/resources"))
        }
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:unchecked", "-Xlint:deprecation"))
}
