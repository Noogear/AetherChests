import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.Sync

val genPkg = project.name
val legacyCompoundNbt = (findProperty("nmsLegacyCompoundNbt")?.toString()?.toBoolean()) ?: false
val playerOpenParam = (findProperty("nmsPlayerOpenParam")?.toString()?.toBoolean()) ?: false
val legacyBlockEntityType = (findProperty("nmsLegacyBlockEntityType")?.toString()?.toBoolean()) ?: false

val syncSharedNms = tasks.register<Sync>("syncSharedNms") {
    inputs.property("genPkg", genPkg)
    inputs.property("legacyCompoundNbt", legacyCompoundNbt)
    inputs.property("playerOpenParam", playerOpenParam)
    inputs.property("legacyBlockEntityType", legacyBlockEntityType)

    from(rootProject.file("nms/shared/src/main/java")) {
        eachFile {
            path = path.replace("com/aether/chests/nms/impl/", "com/aether/chests/nms/$genPkg/")
        }
    }
    includeEmptyDirs = false
    filteringCharset = "UTF-8"
    filter { line: String ->
        var out = line
            .replace("package com.aether.chests.nms.impl;", "package com.aether.chests.nms.$genPkg;")
            .replace("com.aether.chests.nms.impl.", "com.aether.chests.nms.$genPkg.")

        if (legacyBlockEntityType) {
            out = out
                .replace(
                    "import net.minecraft.world.level.block.entity.BlockEntityTypes;",
                    "import net.minecraft.world.level.block.entity.BlockEntityType;"
                )
                .replace("BlockEntityTypes.", "BlockEntityType.")
        }

        if (legacyCompoundNbt) {
            out = out
                .replace("import net.minecraft.world.level.storage.ValueInput;", "import net.minecraft.core.HolderLookup;")
                .replace("import net.minecraft.world.level.storage.ValueOutput;", "import net.minecraft.nbt.CompoundTag;")
                .replace(
                    "protected void loadAdditional(ValueInput input)",
                    "protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries)"
                )
                .replace(
                    "protected void saveAdditional(ValueOutput output)",
                    "protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries)"
                )
        }

        if (playerOpenParam) {
            out = out
                .replace("import net.minecraft.world.entity.ContainerUser;", "")
                .replace("public void startOpen(ContainerUser actor)", "public void startOpen(Player actor)")
                .replace("public void stopOpen(ContainerUser actor)", "public void stopOpen(Player actor)")
                .replace("actor.getLivingEntity()", "actor")
        }

        out
    }
    into(layout.buildDirectory.dir("generated-src/main/java"))
}

extensions.configure<SourceSetContainer> {
    named("main") {
        java.srcDir(syncSharedNms)
    }
}

dependencies {
    "compileOnly"(project(":core"))
}
