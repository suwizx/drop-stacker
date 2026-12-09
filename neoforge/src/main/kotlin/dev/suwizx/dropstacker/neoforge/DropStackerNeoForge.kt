package dev.suwizx.dropstacker.neoforge

import dev.suwizx.dropstacker.command.DropStackerCommand
import dev.suwizx.dropstacker.config.DropStackerConfig
import dev.suwizx.dropstacker.config.ItemRules
import net.neoforged.fml.common.Mod
import net.neoforged.fml.loading.FMLPaths
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.RegisterCommandsEvent
import net.neoforged.neoforge.event.server.ServerStartedEvent
import net.neoforged.neoforge.event.TagsUpdatedEvent
import org.slf4j.LoggerFactory

@Mod("drop_stacker")
class DropStackerNeoForge {
    init {
        DropStackerConfig.configDir = FMLPaths.CONFIGDIR.get()
        DropStackerConfig.load()

        NeoForge.EVENT_BUS.addListener { e: RegisterCommandsEvent ->
            DropStackerCommand.register(e.dispatcher)
            LoggerFactory.getLogger("drop-stacker").info("Registered /dropstacker")
        }
        NeoForge.EVENT_BUS.addListener { _: ServerStartedEvent -> ItemRules.invalidate() }
        NeoForge.EVENT_BUS.addListener { _: TagsUpdatedEvent -> ItemRules.invalidate() }

        LoggerFactory.getLogger("drop-stacker").info("Drop Stacker initialized on NeoForge (max stack size {})", DropStackerConfig.maxStackSize)
    }
}
