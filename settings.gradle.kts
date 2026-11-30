pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "AetherChests"

include(
    "api",
    "core",
    "nms:v1_21_4",
    "nms:v1_21_6",
    "nms:v1_21_9",
    "nms:v26_1",
    "nms:v26_3",
    "plugin"
)
