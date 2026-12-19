package dev.suwizx.dropstacker.neoforge

import dev.suwizx.dropstacker.command.DropStackerCommand
import dev.suwizx.dropstacker.config.DropStackerConfig
import dev.suwizx.dropstacker.config.ItemRules
import dev.suwizx.dropstacker.stack.ItemLifespan
import net.neoforged.fml.common.Mod
import net.neoforged.fml.loading.FMLPaths
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.RegisterCommandsEvent
import net.neoforged.neoforge.event.TagsUpdatedEvent
import net.neoforged.neoforge.event.entity.item.ItemExpireEvent
import net.neoforged.neoforge.event.server.ServerStartedEvent
import org.slf4j.LoggerFactory

@Mod("drop_stacker")
class DropStackerNeoForge {
    init {
        DropStackerConfig.configDir = FMLPaths.CONFIGDIR.get()
        DropStackerConfig.load()
        ItemLifespan.entityLifespan = { it.lifespan }

        NeoForge.EVENT_BUS.addListener { e: RegisterCommandsEvent ->
            DropStackerCommand.register(e.dispatcher)
            LoggerFactory.getLogger("drop-stacker").info("Registered /dropstacker")
        }
        NeoForge.EVENT_BUS.addListener { _: ServerStartedEvent -> ItemRules.invalidate() }
        NeoForge.EVENT_BUS.addListener { _: TagsUpdatedEvent.ServerDataLoad -> ItemRules.invalidate() }
        NeoForge.EVENT_BUS.addListener { e: ItemExpireEvent ->
            if (!DropStackerConfig.enabled) return@addListener
            val target = ItemLifespan.despawnTicks(e.entity)
            if (e.entity.age < target) {
                e.extraLife = maxOf(e.extraLife, target - e.entity.age)
            }
        }

        LoggerFactory.getLogger("drop-stacker").info("Drop Stacker initialized on NeoForge (max stack size {})", DropStackerConfig.maxStackSize)
    }
}
