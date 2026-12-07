plugins { java }

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

dependencies {
    compileOnly(project(":core"))
}

extra["aetherPluginName"] = "AetherChests"
extra["aetherPluginProjects"] = listOf(":api", ":core")

val convention = listOf(
    rootProject.file(".ci-aetherlib/gradle/aether-plugin-convention.gradle"),
    rootProject.projectDir.resolve("../.ci-aetherlib/gradle/aether-plugin-convention.gradle"),
    rootProject.projectDir.resolve("../AetherLib/gradle/aether-plugin-convention.gradle"),
    file(System.getProperty("user.home")).resolve(".m2/repository/com/aether/aether-bom/${libs.versions.aetherLib.get()}/aether-plugin-convention.gradle")
).first { it.isFile }
apply(from = convention)
