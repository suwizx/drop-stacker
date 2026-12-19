package dev.suwizx.dropstacker.stack

import dev.suwizx.dropstacker.accessor.ItemEntityAccessor
import dev.suwizx.dropstacker.config.DropStackerConfig
import dev.suwizx.dropstacker.mixin.EntityAccessor
import net.minecraft.network.syncher.SynchedEntityData.DataValue
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.item.ItemEntity

/**
 * Hides labels behind blocks without a client mod.
 *
 * A vanilla client draws a name tag through walls unless the entity is "discrete" (the crouching
 * flag, as for a sneaking player). The flag is only added to the entity data *sent to clients*;
 * the server-side entity is untouched, so the flag cannot change how the item behaves (slime
 * bounces, sculk vibrations and so on).
 */
object LabelVisibility {
    /** Bit of `Entity.FLAG_SHIFT_KEY_DOWN` in the shared flags byte. */
    const val DISCRETE_FLAG_MASK: Int = 1 shl 1

    fun applyDiscreteFlag(
        entity: Entity,
        values: List<DataValue<*>>,
        broadcast: Boolean = true,
    ): List<DataValue<*>> {
        if (entity !is ItemEntity) return values
        val access = entity as ItemEntityAccessor
        val shouldBeDiscrete = !DropStackerConfig.labelThroughWalls &&
            entity.customName != null &&
            !access.dropstacker_hasForeignName()

        if (!shouldBeDiscrete && (!broadcast || !access.dropstacker_sentDiscrete)) return values

        val flagsKey = EntityAccessor.dropstacker_sharedFlags()
        val serverFlags = entity.entityData.get(flagsKey).toInt()
        val targetFlags = if (shouldBeDiscrete) {
            access.dropstacker_sentDiscrete = true
            (serverFlags or DISCRETE_FLAG_MASK).toByte()
        } else {
            access.dropstacker_sentDiscrete = false
            (serverFlags and DISCRETE_FLAG_MASK.inv()).toByte()
        }
        val discrete = DataValue.create(flagsKey, targetFlags)

        val result = ArrayList<DataValue<*>>(values.size + 1)
        values.filterTo(result) { it.id() != discrete.id() }
        result.add(discrete)
        return result
    }
}
