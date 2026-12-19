package dev.suwizx.dropstacker.stack

import dev.suwizx.dropstacker.config.DropStackerConfig
import net.minecraft.world.entity.item.ItemEntity

object ItemLifespan {
    @Volatile
    var entityLifespan: (ItemEntity) -> Int = { DropStackerConfig.VANILLA_LIFETIME }

    fun despawnTicks(entity: ItemEntity): Int {
        val configured = DropStackerConfig.despawnTicks
        val raw = if (configured != DropStackerConfig.VANILLA_LIFETIME) configured else entityLifespan(entity)
        return raw.coerceIn(1, DropStackerConfig.MAX_DESPAWN_TICKS)
    }
}
