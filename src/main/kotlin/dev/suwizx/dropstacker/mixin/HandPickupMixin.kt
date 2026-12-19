package dev.suwizx.dropstacker.mixin

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod
import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import dev.suwizx.dropstacker.stack.StackEngine
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.animal.allay.Allay
import net.minecraft.world.entity.animal.dolphin.Dolphin
import net.minecraft.world.entity.animal.fox.Fox
import net.minecraft.world.entity.animal.panda.Panda
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.monster.cubemob.SulfurCube
import net.minecraft.world.entity.monster.illager.Pillager
import net.minecraft.world.entity.monster.piglin.Piglin
import net.minecraft.world.entity.npc.villager.Villager
import net.minecraft.world.entity.raid.Raider
import org.spongepowered.asm.mixin.Mixin

@Mixin(
    Mob::class,
    Dolphin::class,
    Panda::class,
    Raider::class,
    Pillager::class,
    Fox::class,
    SulfurCube::class,
    Allay::class,
    Villager::class,
    Piglin::class,
)
abstract class HandPickupMixin {
    @WrapMethod(method = ["pickUpItem"])
    private fun dropstackerPickUpOneStack(level: ServerLevel, item: ItemEntity, original: Operation<Void>) {
        StackEngine.withVanillaSizedPile(item) { original.call(level, item) }
    }
}
