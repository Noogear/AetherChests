import io.papermc.paperweight.userdev.ReobfArtifactConfiguration

plugins {
    `java-library`
    id("io.papermc.paperweight.userdev")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

paperweight.reobfArtifactConfiguration = ReobfArtifactConfiguration.MOJANG_PRODUCTION

extra["nmsLegacyCompoundNbt"] = true
extra["nmsPlayerOpenParam"] = true
extra["nmsLegacyBlockEntityType"] = true

apply(from = rootProject.file("gradle/nms-shared.gradle.kts"))

val devBundleVersion = providers.gradleProperty("nms1214Bundle").getOrElse("1.21.4-R0.1-SNAPSHOT")

dependencies {
    paperweight.paperDevBundle(devBundleVersion)
}

tasks.named<JavaCompile>("compileJava") {
    options.encoding = "UTF-8"
    options.release.set(21)
}
