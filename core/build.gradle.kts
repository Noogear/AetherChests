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
    api(libs.aether.runtime)
    implementation(libs.aether.config.core)
    implementation(libs.aether.config.yaml)
    implementation(libs.aether.config.paper)
    implementation(libs.aether.common)
    implementation(libs.aether.loop)
    implementation(libs.aether.database)
    implementation(libs.aether.command)
    implementation(libs.aether.item)
    implementation(libs.aether.hologram)
    implementation(libs.aether.hook)
    implementation(libs.aether.protection)

    compileOnly(libs.paper.api)
    compileOnly("net.momirealms:craft-engine-core:26.10") {
        isTransitive = false
    }
    compileOnly("net.momirealms:craft-engine-bukkit:26.10") {
        isTransitive = false
    }
    compileOnly(libs.packetevents.spigot)

    testImplementation(libs.paper.api)
    testImplementation("org.mockito:mockito-core:5.14.2")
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
    options.compilerArgs.add("-parameters")
}
