plugins {
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.21" apply false
    id("com.gradleup.shadow") version "9.4.1" apply false
}

allprojects {
    group = "com.aether.chests"
    version = rootProject.version

    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://repo.momirealms.net/releases/")
        maven("https://repo.momirealms.net/snapshots/")
        maven("https://repo.codemc.io/repository/maven-releases/")
        mavenLocal {
            content {
                includeGroup("com.aether")
            }
        }
    }
}
