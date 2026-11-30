plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

dependencies {
    api(project(":api"))
    api(platform(libs.aether.bom))
    api(libs.aether.config.core)
    api(libs.aether.config.yaml)
    api(libs.aether.config.paper)
    api(libs.aether.common)
    api(libs.aether.runtime)
    api(libs.aether.database)
    api(libs.aether.command)
    api(libs.aether.gui)
    api(libs.aether.hologram)
    api(libs.aether.protection)

    compileOnly(libs.paper.api)
    compileOnly("net.momirealms:craft-engine-core:26.10") {
        isTransitive = false
    }
    compileOnly("net.momirealms:craft-engine-bukkit:26.10") {
        isTransitive = false
    }
    compileOnly(libs.packetevents.spigot)

    testImplementation(libs.paper.api)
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
    options.release.set(21)
}
