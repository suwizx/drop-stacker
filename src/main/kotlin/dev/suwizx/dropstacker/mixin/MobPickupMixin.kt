package dev.suwizx.dropstacker.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.suwizx.dropstacker.stack.StackEngine
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.item.ItemEntity
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At

@Mixin(Mob::class)
abstract class MobPickupMixin {
    @WrapOperation(
        method = ["aiStep"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/world/entity/Mob;pickUpItem(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/item/ItemEntity;)V",
            ),
        ],
    )
    private fun dropstackerWrapMobAiPickup(
        instance: Mob,
        level: ServerLevel,
        item: ItemEntity,
        original: Operation<Void>,
    ) {
        StackEngine.withVanillaSizedPile(item) { original.call(instance, level, item) }
    }
}
