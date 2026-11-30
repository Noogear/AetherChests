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



apply(from = rootProject.file("gradle/nms-shared.gradle.kts"))

val devBundleVersion = providers.gradleProperty("nms263Bundle").getOrElse("26.3.build.262-stable")

dependencies {
    paperweight.paperDevBundle(devBundleVersion)
}

configurations.named("reobf") {
    isCanBeConsumed = false
}

tasks.named("reobfJar") {
    enabled = false
}

tasks.named<JavaCompile>("compileJava") {
    options.encoding = "UTF-8"
    options.release.set(25)
}
