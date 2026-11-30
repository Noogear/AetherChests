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

extra["nmsLegacyBlockEntityType"] = true

apply(from = rootProject.file("gradle/nms-shared.gradle.kts"))

val devBundleVersion = providers.gradleProperty("nms26Bundle").getOrElse("26.1.2.build.74-stable")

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
