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
    api(platform("com.aether:aether-bom:1.0.0-SNAPSHOT"))
    api("com.aether:aether-config-core")
    api("com.aether:aether-config-yaml")
    api("com.aether:aether-config-paper")
    api("com.aether:aether-common")
    api("com.aether:aether-runtime")
    api("com.aether:aether-database")
    api("com.aether:aether-command")
    api("com.aether:aether-hologram")

    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    compileOnly("net.momirealms:craft-engine-core:26.10") {
        isTransitive = false
    }
    compileOnly("net.momirealms:craft-engine-bukkit:26.10") {
        isTransitive = false
    }
    compileOnly("com.github.retrooper:packetevents-spigot:2.14.0")

    testImplementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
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
