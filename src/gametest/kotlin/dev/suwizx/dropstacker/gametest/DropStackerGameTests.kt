package dev.suwizx.dropstacker.gametest

import dev.suwizx.dropstacker.accessor.ItemEntityAccessor
import dev.suwizx.dropstacker.config.AgeInheritance
import dev.suwizx.dropstacker.config.DropStackerConfig
import dev.suwizx.dropstacker.config.LabelMode
import dev.suwizx.dropstacker.stack.LabelVisibility
import dev.suwizx.dropstacker.stack.StackEngine
import net.fabricmc.fabric.api.gametest.v1.GameTest
import com.mojang.authlib.GameProfile
import net.minecraft.ChatFormatting
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.commands.CommandSource
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.server.level.ServerEntity
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.minecraft.util.ProblemReporter
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.UpdateInterval
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.HopperBlockEntity
import net.minecraft.world.level.portal.TeleportTransition
import net.minecraft.world.level.storage.TagValueInput
import net.minecraft.world.level.storage.TagValueOutput
import net.minecraft.world.phys.Vec3
import java.util.Optional
import java.util.UUID

/**
 * Server gametests, run by `./gradlew runGameTest` (and so by `./gradlew build`).
 *
 * The save/load tests round-trip an entity through NBT in memory, which is the same path a world
 * save, chunk unload, `/data merge` or portal trip takes, without needing a server restart.
 */
class DropStackerGameTests {
    @GameTest
    fun oversizedPileSurvivesSaveLoad(helper: GameTestHelper) {
        val tag = save(helper, pile(helper, 110))
        helper.assertTrue(tag.getCompoundOrEmpty("Item").getIntOr("count", -1) == 99, "saved Item.count should be capped at 99, tag: $tag")
        helper.assertTrue(tag.getIntOr(COUNT_KEY, -1) == 110, "saved $COUNT_KEY should be 110, tag: $tag")

        val loaded = load(helper, tag)
        helper.assertTrue(!loaded.isRemoved, "loaded pile was discarded")
        helper.assertTrue(loaded.item.`is`(Items.DIAMOND), "loaded pile should be diamonds, got ${loaded.item}")
        helper.assertTrue(loaded.item.count == 110, "loaded pile should hold 110, got ${loaded.item.count}")
        helper.succeed()
    }

    @GameTest
    fun pileAtVanillaLimitHasNoExtraField(helper: GameTestHelper) {
        val tag = save(helper, pile(helper, 99))
        helper.assertTrue(!tag.contains(COUNT_KEY), "a 99 pile needs no $COUNT_KEY, tag: $tag")

        val loaded = load(helper, tag)
        helper.assertTrue(loaded.item.count == 99, "loaded pile should hold 99, got ${loaded.item.count}")
        helper.succeed()
    }

    @GameTest
    fun thousandPileSurvivesSaveLoad(helper: GameTestHelper) {
        val loaded = load(helper, save(helper, pile(helper, 1000)))
        helper.assertTrue(!loaded.isRemoved, "loaded pile was discarded")
        helper.assertTrue(loaded.item.count == 1000, "loaded pile should hold 1000, got ${loaded.item.count}")
        helper.succeed()
    }

    /** An admin's `/data merge ... {Item:{count:50}}` must win over a leftover extra field. */
    @GameTest
    fun editedCountBeatsStaleExtraField(helper: GameTestHelper) {
        val tag = save(helper, pile(helper, 99))
        tag.getCompoundOrEmpty("Item").putInt("count", 50)
        tag.putInt(COUNT_KEY, 110)

        val loaded = load(helper, tag)
        helper.assertTrue(loaded.item.count == 50, "edited count should win, got ${loaded.item.count}")
        helper.succeed()
    }

    @GameTest
    fun mergeOnSpawn(helper: GameTestHelper) {
        val pos = helper.absoluteVec(Vec3(2.5, 2.0, 2.5))
        for (count in intArrayOf(40, 40, 30)) {
            helper.level.addFreshEntity(ItemEntity(helper.level, pos.x, pos.y, pos.z, ItemStack(Items.DIAMOND, count)))
        }

        val alive = helper.getEntities(EntityTypes.ITEM).filter { it.isAlive }
        helper.assertTrue(alive.size == 1, "expected one merged pile, got ${alive.size}: ${alive.map { it.item }}")
        helper.assertTrue(alive[0].item.count == 110, "merged pile should hold 110, got ${alive[0].item.count}")
        alive.forEach { it.discard() }
        helper.succeed()
    }

    /** A thrown drop keeps its throw animation: it must not join a pile while it is still flying. */
    @GameTest
    fun thrownItemDoesNotMergeInFlight(helper: GameTestHelper) {
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 100))
        val thrown = thrownItem(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 1))
        helper.level.addFreshEntity(thrown)

        helper.assertTrue(thrown.isAlive && thrown.item.count == 1, "a flying drop must not merge on spawn")
        helper.assertTrue(StackEngine.absorbNeighbours(pile) == 0 && thrown.isAlive, "a pile must not catch a flying drop")
        aliveItems(helper).forEach { it.discard() }
        helper.succeed()
    }

    @GameTest
    fun landedItemJoinsTheBiggerPile(helper: GameTestHelper) {
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 100))
        val thrown = thrownItem(helper, Vec3(4.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 1))
        val thrownPos = thrown.position()
        val thrownVel = thrown.deltaMovement
        helper.level.addFreshEntity(thrown)
        thrown.setOnGround(true)

        StackEngine.absorbNeighbours(thrown)
        helper.assertTrue(!thrown.isAlive, "the landed drop should have joined the pile")
        helper.assertTrue(pile.isAlive && pile.item.count == 101, "the pile should hold 101, got ${pile.item.count}")
        helper.assertTrue(pile.position() == thrownPos, "the surviving pile should move to the newer landed drop, got ${pile.position()} != $thrownPos")
        helper.assertTrue(pile.deltaMovement == thrownVel, "the surviving pile should inherit velocity, got ${pile.deltaMovement} != $thrownVel")
        helper.assertTrue(pile.onGround(), "the surviving pile should inherit onGround state")
        pile.discard()
        helper.succeed()
    }

    @GameTest
    fun bigPileSurvivesAndMovesToNewerSmallItem(helper: GameTestHelper) = withConfig({
        mergeOnSpawn = false
    }) {
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 100))
        val small = spawnPile(helper, Vec3(5.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 5))
        val smallPos = small.position()
        StackEngine.absorbNeighbours(small)

        helper.assertTrue(pile.isAlive && pile.item.count == 105, "the big pile should remain the survivor with 105, got ${pile.item.count}")
        helper.assertTrue(!small.isAlive, "the small item should be gone")
        helper.assertTrue(pile.position() == smallPos, "the surviving pile should move to the newer small item, got ${pile.position()} != $smallPos")
        pile.discard()
        helper.succeed()
    }

    /**
     * Merge-on-spawn moves the existing pile to each newly spawned drop (inheriting velocity and
     * ground state) while keeping the existing pile alive and leaving the discarded drop's count
     * intact for Ledger.
     */
    @GameTest
    fun mergeOnSpawnMovesPileToNewestDrop(helper: GameTestHelper) {
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 40))

        val drop1Pos = helper.absoluteVec(Vec3(4.5, 2.0, 2.5))
        val drop1Vel = Vec3(0.2, 0.15, -0.05)
        val drop1 = ItemEntity(helper.level, drop1Pos.x, drop1Pos.y, drop1Pos.z, ItemStack(Items.DIAMOND, 30), drop1Vel.x, drop1Vel.y, drop1Vel.z)
        drop1.setOnGround(false)
        helper.level.addFreshEntity(drop1)

        helper.assertTrue(pile.isAlive && pile.item.count == 70, "existing pile should hold 70, got ${pile.item.count}")
        helper.assertTrue(drop1.isRemoved && drop1.item.count == 30, "first drop should be discarded with its original count 30, got ${drop1.item.count}")
        helper.assertTrue(pile.position() == drop1Pos, "pile should move to first drop, got ${pile.position()} != $drop1Pos")
        helper.assertTrue(pile.deltaMovement == drop1Vel, "pile should inherit first drop velocity, got ${pile.deltaMovement} != $drop1Vel")
        helper.assertTrue(!pile.onGround(), "pile should inherit first drop onGround=false")

        val drop2Pos = helper.absoluteVec(Vec3(3.5, 2.5, 4.5))
        val drop2Vel = Vec3(0.0, 0.0, 0.1)
        val drop2 = ItemEntity(helper.level, drop2Pos.x, drop2Pos.y, drop2Pos.z, ItemStack(Items.DIAMOND, 20), drop2Vel.x, drop2Vel.y, drop2Vel.z)
        drop2.setOnGround(true)
        helper.level.addFreshEntity(drop2)

        helper.assertTrue(pile.isAlive && pile.item.count == 90, "existing pile should hold 90, got ${pile.item.count}")
        helper.assertTrue(drop2.isRemoved && drop2.item.count == 20, "second drop should be discarded with its original count 20, got ${drop2.item.count}")
        helper.assertTrue(pile.position() == drop2Pos, "pile should move to second drop, got ${pile.position()} != $drop2Pos")
        helper.assertTrue(pile.deltaMovement == drop2Vel, "pile should inherit second drop velocity, got ${pile.deltaMovement} != $drop2Vel")
        helper.assertTrue(pile.onGround(), "pile should inherit second drop onGround=true")

        pile.discard()
        helper.succeed()
    }

    @GameTest
    fun periodicScanMovesPileToNewestItemAcrossAges(helper: GameTestHelper) = withConfig({
        mergeOnSpawn = false
        ageInheritance = AgeInheritance.OLDEST
    }) {
        fun runScenario(scanOldestFirst: Boolean) {
            val biggest = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 100))
            val oldest = spawnPile(helper, Vec3(3.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 10))
            val newestPos = helper.absoluteVec(Vec3(4.5, 2.0, 3.5))
            val newestVel = Vec3(0.2, 0.1, 0.0)
            val newest = ItemEntity(helper.level, newestPos.x, newestPos.y, newestPos.z, ItemStack(Items.DIAMOND, 5), newestVel.x, newestVel.y, newestVel.z)
            newest.setOnGround(true)
            helper.level.addFreshEntity(newest)
            val middle = spawnPile(helper, Vec3(2.5, 2.0, 4.5), ItemStack(Items.DIAMOND, 20))

            (biggest as ItemEntityAccessor).dropstacker_setAge(200)
            (oldest as ItemEntityAccessor).dropstacker_setAge(500)
            (newest as ItemEntityAccessor).dropstacker_setAge(50)
            (middle as ItemEntityAccessor).dropstacker_setAge(100)

            StackEngine.absorbNeighbours(if (scanOldestFirst) oldest else biggest)

            helper.assertTrue(biggest.isAlive && biggest.item.count == 135, "biggest pile should survive with 135, got ${biggest.item.count}")
            helper.assertTrue(!oldest.isAlive && !newest.isAlive && !middle.isAlive, "all other drops should be absorbed")
            helper.assertTrue(biggest.position() == newestPos, "surviving pile should move to newest drop, got ${biggest.position()} != $newestPos")
            helper.assertTrue(biggest.deltaMovement == newestVel, "surviving pile should inherit newest velocity, got ${biggest.deltaMovement} != $newestVel")
            helper.assertTrue(biggest.onGround(), "surviving pile should inherit newest onGround")
            helper.assertTrue(biggest.age == 500, "OLDEST inheritance should still set age to 500, got ${biggest.age}")
            biggest.discard()
        }

        runScenario(scanOldestFirst = true)
        runScenario(scanOldestFirst = false)
        helper.succeed()
    }

    @GameTest
    fun olderItemScanningFirstDoesNotMoveNewerPile(helper: GameTestHelper) = withConfig({
        mergeOnSpawn = false
    }) {
        val olderPos = helper.absoluteVec(Vec3(2.5, 2.0, 2.5))
        val older = ItemEntity(helper.level, olderPos.x, olderPos.y, olderPos.z, ItemStack(Items.DIAMOND, 5), 0.3, 0.0, 0.0)
        older.setOnGround(true)
        helper.level.addFreshEntity(older)

        val newerPos = helper.absoluteVec(Vec3(5.5, 2.0, 2.5))
        val newerVel = Vec3(0.0, 0.1, 0.2)
        val newerPile = ItemEntity(helper.level, newerPos.x, newerPos.y, newerPos.z, ItemStack(Items.DIAMOND, 100), newerVel.x, newerVel.y, newerVel.z)
        newerPile.setOnGround(false)
        helper.level.addFreshEntity(newerPile)

        (older as ItemEntityAccessor).dropstacker_setAge(300)
        (newerPile as ItemEntityAccessor).dropstacker_setAge(20)

        StackEngine.absorbNeighbours(older)

        helper.assertTrue(newerPile.isAlive && newerPile.item.count == 105, "newer pile should survive with 105, got ${newerPile.item.count}")
        helper.assertTrue(!older.isAlive, "older item should be absorbed")
        helper.assertTrue(newerPile.position() == newerPos, "newer pile must not move to older item, got ${newerPile.position()} != $newerPos")
        helper.assertTrue(newerPile.deltaMovement == newerVel, "newer pile velocity must stay unchanged")
        helper.assertTrue(!newerPile.onGround(), "newer pile onGround must stay unchanged")
        newerPile.discard()
        helper.succeed()
    }

    @GameTest
    fun unmergedNewerItemDoesNotMovePile(helper: GameTestHelper) = withConfig({
        maxStackSize = 100
    }) {
        val fullPile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 100))
        val fullPos = fullPile.position()
        val extra = spawnPile(helper, Vec3(4.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 10))
        StackEngine.absorbNeighbours(extra)
        StackEngine.absorbNeighbours(fullPile)

        helper.assertTrue(fullPile.position() == fullPos, "a full pile must not move to an unmerged drop, got ${fullPile.position()} != $fullPos")
        helper.assertTrue(fullPile.item.count == 100 && extra.isAlive && extra.item.count == 10, "no items should merge past maxStackSize")
        fullPile.discard()
        extra.discard()

        DropStackerConfig.mergeOnSpawn = false
        val partial = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 60))
        val filler = spawnPile(helper, Vec3(3.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 40))
        val newest = spawnPile(helper, Vec3(4.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 10))
        val fillerPos = filler.position()
        val newestPos = newest.position()
        (partial as ItemEntityAccessor).dropstacker_setAge(300)
        (filler as ItemEntityAccessor).dropstacker_setAge(200)
        (newest as ItemEntityAccessor).dropstacker_setAge(10)

        StackEngine.absorbNeighbours(partial)

        helper.assertTrue(partial.item.count == 100, "pile should fill to maxStackSize=100, got ${partial.item.count}")
        if (newest.isAlive && newest.item.count == 10) {
            helper.assertTrue(partial.position() == fillerPos, "skipped newer item must not pull the pile, got ${partial.position()} != $fillerPos")
        } else {
            helper.assertTrue(partial.position() == newestPos, "merged newer item should pull the pile, got ${partial.position()} != $newestPos")
        }
        aliveItems(helper).forEach { it.discard() }
        helper.succeed()
    }

    @GameTest
    fun tryToMergeMovesToNewerItemOnlyWhenMerged(helper: GameTestHelper) = withConfig({
        mergeOnSpawn = false
        maxStackSize = 100
        ageInheritance = AgeInheritance.OLDEST
    }) {
        val receiver = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 50))
        val newer = spawnPile(helper, Vec3(4.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 30))
        val older = spawnPile(helper, Vec3(5.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 20))
        val cappedOut = spawnPile(helper, Vec3(6.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 10))
        val newerPos = newer.position()

        (receiver as ItemEntityAccessor).dropstacker_setAge(200)
        (newer as ItemEntityAccessor).dropstacker_setAge(50)
        (older as ItemEntityAccessor).dropstacker_setAge(400)
        (cappedOut as ItemEntityAccessor).dropstacker_setAge(1)

        TRY_TO_MERGE.invoke(receiver, newer)
        helper.assertTrue(receiver.item.count == 80 && !newer.isAlive, "receiver should merge newer item to 80")
        helper.assertTrue(receiver.position() == newerPos, "tryToMerge should move receiver to newer item, got ${receiver.position()} != $newerPos")

        TRY_TO_MERGE.invoke(receiver, older)
        helper.assertTrue(receiver.item.count == 100 && !older.isAlive, "receiver should merge older item to 100")
        helper.assertTrue(receiver.position() == newerPos, "tryToMerge must not move receiver to older item, got ${receiver.position()} != $newerPos")

        TRY_TO_MERGE.invoke(receiver, cappedOut)
        helper.assertTrue(receiver.item.count == 100 && cappedOut.isAlive && cappedOut.item.count == 10, "capped receiver must not merge")
        helper.assertTrue(receiver.position() == newerPos, "unmerged newer item must not move capped receiver, got ${receiver.position()} != $newerPos")

        aliveItems(helper).forEach { it.discard() }
        helper.succeed()
    }

    /**
     * Players pick a pile up one vanilla stack per touch. Logging mods such as Ledger record the
     * picked-up stack with the vanilla item codec, which rejects counts above 99.
     */
    @GameTest
    fun playerPicksUpOneStackPerTouch(helper: GameTestHelper) {
        val player = helper.makeMockPlayer(GameType.SURVIVAL)
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.COBBLESTONE, 200))
        pile.setNoPickUpDelay()

        pile.playerTouch(player)
        helper.assertTrue(player.inventory.countItem(Items.COBBLESTONE) == 64, "one touch should take one stack, got ${player.inventory.countItem(Items.COBBLESTONE)}")
        helper.assertTrue(pile.isAlive && pile.item.count == 136, "136 should stay on the ground, got ${pile.item.count}")

        repeat(3) { pile.playerTouch(player) }
        helper.assertTrue(player.inventory.countItem(Items.COBBLESTONE) == 200, "all 200 should be picked up, got ${player.inventory.countItem(Items.COBBLESTONE)}")
        helper.assertTrue(aliveItems(helper).isEmpty(), "the pile should be gone")
        helper.succeed()
    }

    /** A player with a full inventory standing on a pile must not cause any change (and so no packet). */
    @GameTest
    fun fullInventoryLeavesPileUntouched(helper: GameTestHelper) {
        val player = helper.makeMockPlayer(GameType.SURVIVAL)
        for (slot in 0 until player.inventory.containerSize) player.inventory.setItem(slot, ItemStack(Items.DIRT, 64))
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.COBBLESTONE, 200))
        pile.setNoPickUpDelay()
        val before = pile.item

        pile.playerTouch(player)
        helper.assertTrue(pile.item === before && before.count == 200, "pile should be the untouched stack, got ${pile.item}")
        helper.succeed()
    }

    /**
     * A new drop joins the pile already lying there instead of swallowing it, so the dropped entity
     * still holds exactly what was dropped (which is what Ledger logs as the drop).
     */
    @GameTest
    fun newDropJoinsExistingPile(helper: GameTestHelper) {
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 100))
        val drop = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 64))

        helper.assertTrue(pile.isAlive && pile.item.count == 164, "existing pile should hold 164, got ${pile.item.count}")
        helper.assertTrue(drop.isRemoved, "the new drop should have joined the pile")
        helper.assertTrue(drop.item.count == 64, "the joined drop should still report what was dropped, got ${drop.item.count}")
        pile.discard()
        helper.succeed()
    }

    /**
     * A hopper used to put a whole oversized pile into one slot, where vanilla's `setItem` trims it
     * to 64 and the rest was deleted. Every item must end up either in the hopper or still on the
     * ground.
     */
    @GameTest
    fun hopperTakesOversizedPileWithoutLoss(helper: GameTestHelper) {
        val hopperPos = BlockPos(1, 1, 1)
        helper.setBlock(hopperPos, Blocks.HOPPER)
        val hopper = helper.getBlockEntity(hopperPos, HopperBlockEntity::class.java)
        val pile = spawnPile(helper, Vec3(1.5, 2.0, 1.5), ItemStack(Items.COBBLESTONE, 200))

        repeat(5) {
            HopperBlockEntity.addItem(hopper, pile)
            val inHopper = (0 until hopper.containerSize).sumOf { hopper.getItem(it).count }
            val onGround = aliveItems(helper).sumOf { it.item.count }
            helper.assertTrue(inHopper + onGround == 200, "items lost: $inHopper in hopper + $onGround on ground != 200")
            for (slot in 0 until hopper.containerSize) {
                helper.assertTrue(hopper.getItem(slot).count <= 64, "slot $slot is oversized: ${hopper.getItem(slot)}")
            }
        }
        helper.assertTrue(aliveItems(helper).isEmpty(), "the pile should be fully collected")
        helper.succeed()
    }

    /** Villagers, allays and piglins store pickups in a [SimpleContainer], which trimmed the same way. */
    @GameTest
    fun simpleContainerSplitsOversizedStack(helper: GameTestHelper) {
        val roomy = SimpleContainer(8)
        val noRest = roomy.addItem(ItemStack(Items.WHEAT_SEEDS, 200))
        helper.assertTrue(noRest.isEmpty, "everything should fit, got rest $noRest")
        helper.assertTrue(roomy.countItem(Items.WHEAT_SEEDS) == 200, "container should hold 200, got ${roomy.countItem(Items.WHEAT_SEEDS)}")

        val tight = SimpleContainer(2)
        val rest = tight.addItem(ItemStack(Items.WHEAT_SEEDS, 200))
        helper.assertTrue(tight.countItem(Items.WHEAT_SEEDS) == 128, "container should hold 128, got ${tight.countItem(Items.WHEAT_SEEDS)}")
        helper.assertTrue(rest.count == 72, "rest should be 72, got ${rest.count}")
        helper.succeed()
    }

    /** Dolphins take the whole ground stack into their hand; a hand stack over 99 cannot be saved. */
    @GameTest
    fun dolphinTakesAtMostOneStack(helper: GameTestHelper) {
        val dolphin = helper.spawn(EntityTypes.DOLPHIN, Vec3(2.5, 2.0, 2.5))
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.COD, 200))

        PICK_UP_ITEM.invoke(dolphin, helper.level, pile)

        val held = dolphin.getItemBySlot(EquipmentSlot.MAINHAND)
        val onGround = aliveItems(helper).sumOf { it.item.count }
        helper.assertTrue(held.count <= held.maxStackSize, "dolphin holds an oversized stack: $held")
        helper.assertTrue(held.count + onGround == 200, "items lost: ${held.count} held + $onGround on ground != 200")
        dolphin.discard()
        helper.succeed()
    }

    @GameTest
    fun zombieTakesAtMostOneStackAndSavesCleanly(helper: GameTestHelper) {
        val zombie = helper.spawn(EntityTypes.ZOMBIE, Vec3(2.5, 2.0, 2.5))
        zombie.setCanPickUpLoot(true)
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.COBBLESTONE, 200))

        PICK_UP_ITEM.invoke(zombie, helper.level, pile)

        val held = zombie.getItemBySlot(EquipmentSlot.MAINHAND)
        val onGround = aliveItems(helper).sumOf { it.item.count }
        helper.assertTrue(held.count <= held.maxStackSize, "zombie holds an oversized stack: $held")
        helper.assertTrue(held.count + onGround == 200, "items lost: ${held.count} held + $onGround on ground != 200")
        val problems = ProblemReporter.Collector()
        zombie.saveWithoutId(TagValueOutput.createWithContext(problems, helper.level.registryAccess()))
        helper.assertTrue(!problems.hasAnyProblems(), "zombie save failed: ${problems.treeReport}")
        zombie.discard()
        aliveItems(helper).forEach { it.discard() }
        helper.succeed()
    }

    @GameTest
    fun villagerPartialPickupSyncsLabelAndCount(helper: GameTestHelper) = withConfig({
        showDespawnTimer = false
    }) {
        val villager = helper.spawn(EntityTypes.VILLAGER, Vec3(2.5, 2.0, 2.5))
        val inv = villager.inventory
        for (slot in 0 until inv.containerSize - 1) inv.setItem(slot, ItemStack(Items.DIRT, 64))
        inv.setItem(inv.containerSize - 1, ItemStack(Items.WHEAT_SEEDS, 40))

        val smallPile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.WHEAT_SEEDS, 40))
        PICK_UP_ITEM.invoke(villager, helper.level, smallPile)
        helper.assertTrue(smallPile.isAlive && smallPile.item.count == 16, "expected 16 remaining, got ${smallPile.item.count}")
        helper.assertTrue(smallPile.customName?.string?.contains("16") == true, "label should update to 16, got '${smallPile.customName?.string}'")
        smallPile.discard()

        inv.setItem(inv.containerSize - 1, ItemStack(Items.WHEAT_SEEDS, 40))
        val bigPile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.WHEAT_SEEDS, 200))
        PICK_UP_ITEM.invoke(villager, helper.level, bigPile)
        helper.assertTrue(bigPile.isAlive && bigPile.item.count == 176, "expected 176 remaining, got ${bigPile.item.count}")
        helper.assertTrue(bigPile.customName?.string?.contains("176") == true, "label should update to 176, got '${bigPile.customName?.string}'")
        bigPile.discard()
        villager.discard()
        helper.succeed()
    }

    @GameTest
    fun foxDoesNotSpawnOversizedRemainder(helper: GameTestHelper) {
        val fox = helper.spawn(EntityTypes.FOX, Vec3(2.5, 2.0, 2.5))
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.SWEET_BERRIES, 200))

        PICK_UP_ITEM.invoke(fox, helper.level, pile)

        val held = fox.getItemBySlot(EquipmentSlot.MAINHAND)
        val onGround = aliveItems(helper).sumOf { it.item.count }
        helper.assertTrue(held.count == 1, "fox should hold 1 berry, got $held")
        helper.assertTrue(held.count + onGround == 200, "items lost: ${held.count} held + $onGround on ground != 200")
        helper.assertTrue(pile.isAlive, "original pile should stay alive instead of being discarded and re-dropped oversized")
        fox.discard()
        aliveItems(helper).forEach { it.discard() }
        helper.succeed()
    }

    @GameTest
    fun removeDiscardedKeepsCollectingPileAlive(helper: GameTestHelper) {
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.COBBLESTONE, 200))
        val idBefore = pile.id

        StackEngine.withVanillaSizedPile(pile) {
            pile.remove(Entity.RemovalReason.DISCARDED)
        }

        helper.assertTrue(pile.isAlive && !pile.isRemoved && pile.id == idBefore, "pile should remain the same alive entity")
        helper.assertTrue(pile.item.count == 136, "overflow 136 should stay on the same entity, got ${pile.item.count}")
        pile.discard()
        helper.succeed()
    }

    /**
     * Code that runs inside a player pickup (an advancement reward function, another mod's
     * listener) can drop an item of the same kind. That drop must not vanish: it used to join the
     * pile being collected and was then overwritten when the rest of the pile was put back.
     */
    @GameTest
    fun dropSpawnedDuringPlayerPickupIsKept(helper: GameTestHelper) {
        var dropped = false
        val player = object : Player(helper.level, GameProfile(UUID.randomUUID(), "pickup-listener")) {
            override fun gameMode() = GameType.SURVIVAL

            override fun onItemPickup(entity: ItemEntity) {
                super.onItemPickup(entity)
                if (!dropped) {
                    dropped = true
                    spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.COBBLESTONE, 10))
                }
            }
        }
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.COBBLESTONE, 100))
        pile.setNoPickUpDelay()

        pile.playerTouch(player)

        val held = player.inventory.countItem(Items.COBBLESTONE)
        val onGround = aliveItems(helper).sumOf { it.item.count }
        helper.assertTrue(dropped, "the pickup listener never ran")
        helper.assertTrue(held == 64, "one touch should take one stack, got $held")
        helper.assertTrue(held + onGround == 110, "items lost or duplicated: $held held + $onGround on ground != 110")
        helper.succeed()
    }

    /**
     * `/dropstacker` changes the config, reports what it did, rejects out-of-range values, and is
     * refused below permission level 2. Runs through the real dispatcher, as a typed command would.
     */
    @GameTest
    fun dropstackerCommandChangesConfig(helper: GameTestHelper) {
        val server = helper.level.server
        val messages = mutableListOf<String>()
        val capture = object : CommandSource {
            override fun sendSystemMessage(message: Component) {
                messages += message.string
            }

            override fun acceptsSuccess() = true
            override fun acceptsFailure() = true
            override fun shouldInformAdmins() = false
        }
        val source = server.createCommandSourceStack(helper.level).withSource(capture)
        val gamemaster = source.withPermission(LevelBasedPermissionSet.GAMEMASTER)
        val moderator = source.withPermission(LevelBasedPermissionSet.MODERATOR)
        fun run(command: String) = server.commands.performPrefixedCommand(gamemaster, command)

        val before = with(DropStackerConfig) { listOf(enabled, maxStackSize, scanInterval, maxScanInterval, radius, verticalRadius) }
        try {
            DropStackerConfig.maxScanInterval = 5
            run("dropstacker set maxStackSize 500")
            run("dropstacker set scanInterval 7")
            run("dropstacker set radius 6.5")
            run("dropstacker set verticalRadius 3")
            helper.assertTrue(DropStackerConfig.maxStackSize == 500, "maxStackSize should be 500, got ${DropStackerConfig.maxStackSize}")
            helper.assertTrue(DropStackerConfig.scanInterval == 7, "scanInterval should be 7, got ${DropStackerConfig.scanInterval}")
            helper.assertTrue(DropStackerConfig.maxScanInterval == 7, "maxScanInterval should follow scanInterval up to 7, got ${DropStackerConfig.maxScanInterval}")
            helper.assertTrue(DropStackerConfig.radius == 6.5, "radius should be 6.5, got ${DropStackerConfig.radius}")
            helper.assertTrue(DropStackerConfig.verticalRadius == 3.0, "verticalRadius should be 3.0, got ${DropStackerConfig.verticalRadius}")
            helper.assertTrue(
                messages == listOf("maxStackSize = 500", "scanInterval = 7", "radius = 6.5", "verticalRadius = 3.0"),
                "unexpected replies: $messages",
            )

            run("dropstacker set radius 65")
            run("dropstacker set maxStackSize 0")
            helper.assertTrue(DropStackerConfig.radius == 6.5 && DropStackerConfig.maxStackSize == 500, "out-of-range values must be rejected")

            messages.clear()
            run("dropstacker toggle")
            helper.assertTrue(!DropStackerConfig.enabled && messages == listOf("Drop Stacker is now disabled."), "toggle should disable, replies: $messages")
            run("dropstacker toggle")
            helper.assertTrue(DropStackerConfig.enabled, "second toggle should enable again")

            messages.clear()
            run("dropstacker stats")
            helper.assertTrue(messages.firstOrNull() == "Drop Stacker stats", "stats should start with its heading, got $messages")
            helper.assertTrue("  maxStackSize: 500" in messages, "stats should report maxStackSize, got $messages")

            messages.clear()
            run("dropstacker resetstats")
            helper.assertTrue(messages == listOf("Stats reset.") && StackEngine.mergesPerformed == 0L, "resetstats should zero the stats, replies: $messages")

            server.commands.performPrefixedCommand(moderator, "dropstacker set maxStackSize 42")
            helper.assertTrue(DropStackerConfig.maxStackSize == 500, "a level-1 source must not run /dropstacker")
        } finally {
            with(DropStackerConfig) {
                enabled = before[0] as Boolean
                maxStackSize = before[1] as Int
                scanInterval = before[2] as Int
                maxScanInterval = before[3] as Int
                radius = before[4] as Double
                verticalRadius = before[5] as Double
                save()
            }
        }
        helper.succeed()
    }

    /** The mod's own label is saved as the entity's custom name and must still be recognised after a reload. */
    @GameTest
    fun labelKeepsUpdatingAfterReload(helper: GameTestHelper) {
        val loaded = load(helper, save(helper, pile(helper, 200)))
        helper.assertTrue(StackEngine.isMergeable(loaded, loaded.item), "a reloaded pile must still be mergeable")

        loaded.item = loaded.item.copyWithCount(150)
        val label = loaded.customName?.string ?: ""
        helper.assertTrue(label.contains("150"), "label should show the new count, got '$label'")
        helper.succeed()
    }

    @GameTest
    fun foreignNameSurvivesReload(helper: GameTestHelper) {
        val named = pile(helper, 20)
        named.customName = Component.literal("Bob")
        val loaded = load(helper, save(helper, named))

        loaded.item = loaded.item.copyWithCount(10)
        helper.assertTrue(loaded.customName?.string == "Bob", "a real name must not be replaced, got '${loaded.customName?.string}'")
        helper.assertTrue(!StackEngine.isMergeable(loaded, loaded.item), "a named drop must not be merged")
        helper.succeed()
    }

    /** Vanilla only merges drops reserved for the same player (`target`); so must the mod. */
    @GameTest
    fun reservedDropsDoNotMergeWithOthers(helper: GameTestHelper) {
        val pos = helper.absoluteVec(Vec3(2.5, 2.0, 2.5))
        val reserved = ItemEntity(helper.level, pos.x, pos.y, pos.z, ItemStack(Items.DIAMOND, 10))
        reserved.setTarget(UUID.randomUUID())
        helper.level.addFreshEntity(reserved)
        helper.level.addFreshEntity(ItemEntity(helper.level, pos.x, pos.y, pos.z, ItemStack(Items.DIAMOND, 10)))

        val alive = aliveItems(helper)
        helper.assertTrue(alive.size == 2, "reserved and public drops must stay apart, got ${alive.map { it.item }}")
        alive.forEach { it.discard() }
        helper.succeed()
    }

    /** The defaults must keep rendering exactly the label the mod always had. */
    @GameTest
    fun defaultLabelLooksAsBefore(helper: GameTestHelper) {
        val label = pile(helper, 200).customName?.string
        helper.assertTrue(label == "[×200 | 5:00]", "unexpected default label '$label'")
        helper.succeed()
    }

    @GameTest
    fun labelFormatIsConfigurable(helper: GameTestHelper) = withConfig({
        labelFormat = "&f{count}"
    }) {
        val name = pile(helper, 200).customName
        helper.assertTrue(name?.string == "200", "label should be the bare count, got '${name?.string}'")
        val color = name?.visitUnbounded(FormattedText.StyledContentConsumer { style, text -> if (text.isNotEmpty()) Optional.of(style) else Optional.empty() }, Style.EMPTY)?.orElse(null)?.color
        helper.assertTrue(color == TextColor.fromLegacyFormat(ChatFormatting.WHITE), "count should be white, got $color")

        DropStackerConfig.labelFormat = "&#ff8800{stacks} stacks{timer}"
        DropStackerConfig.timerFormat = " &7({time})"
        val styled = pile(helper, 130).customName
        helper.assertTrue(styled?.string == "3 stacks (5:00)", "unexpected label '${styled?.string}'")
        helper.succeed()
    }

    /** `OVERSIZED_ONLY` labels a pile only once it is larger than one vanilla stack of its item. */
    @GameTest
    fun oversizedOnlyLabelsPilesAboveOneStack(helper: GameTestHelper) = withConfig({
        labelMode = LabelMode.OVERSIZED_ONLY
    }) {
        helper.assertTrue(pile(helper, 64).customName == null, "a full stack of 64 needs no label")
        helper.assertTrue(pile(helper, 65).customName != null, "65 diamonds should be labelled")
        helper.assertTrue(itemPile(helper, ItemStack(Items.TOTEM_OF_UNDYING, 1)).customName == null, "a single totem needs no label")
        helper.assertTrue(itemPile(helper, ItemStack(Items.TOTEM_OF_UNDYING, 2)).customName != null, "two totems should be labelled")
        helper.succeed()
    }

    /** With `labelThroughWalls` off, clients are told a labelled pile is "discrete", which hides its name tag behind blocks. */
    @GameTest
    fun labelCanBeHiddenBehindWalls(helper: GameTestHelper) = withConfig({
        labelThroughWalls = false
    }) {
        val labelled = pile(helper, 200)
        val sent = LabelVisibility.applyDiscreteFlag(labelled, labelled.entityData.nonDefaultValues!!)
        val flags = sent.single { it.id() == 0 }.value() as Byte
        helper.assertTrue(flags.toInt() and LabelVisibility.DISCRETE_FLAG_MASK != 0, "labelled pile should be sent as discrete, flags $flags")

        DropStackerConfig.labelThroughWalls = true
        val pairingBeforeBroadcast = LabelVisibility.applyDiscreteFlag(labelled, labelled.entityData.nonDefaultValues!!, broadcast = false)
        helper.assertTrue(pairingBeforeBroadcast.none { it.id() == 0 }, "per-viewer pairing must not prematurely clear broadcast state")
        val cleared = LabelVisibility.applyDiscreteFlag(labelled, labelled.entityData.nonDefaultValues!!, broadcast = true)
        val clearedFlags = cleared.singleOrNull { it.id() == 0 }?.value() as? Byte
        helper.assertTrue(
            clearedFlags != null && clearedFlags.toInt() and LabelVisibility.DISCRETE_FLAG_MASK == 0,
            "turning labelThroughWalls back on should clear the discrete flag on broadcast, got $clearedFlags",
        )
        val unchanged = LabelVisibility.applyDiscreteFlag(labelled, labelled.entityData.nonDefaultValues!!, broadcast = true)
        helper.assertTrue(unchanged.none { it.id() == 0 }, "nothing should change once the discrete flag is cleared")
        helper.succeed()
    }

    @GameTest
    fun disabledModDoesNotLabelNewItems(helper: GameTestHelper) = withConfig({
        enabled = true
    }) {
        val existing = pile(helper, 200)
        helper.assertTrue(existing.customName != null, "enabled mod should label existing pile")

        DropStackerConfig.enabled = false
        val drop = pile(helper, 200)
        helper.assertTrue(drop.customName == null, "disabled mod must not label new items, got '${drop.customName?.string}'")

        existing.item = existing.item.copyWithCount(8)
        helper.assertTrue(existing.customName == null, "disabled mod should clear stale Drop Stacker label on update, got '${existing.customName?.string}'")
        helper.succeed()
    }

    @GameTest
    fun foreignNamedItemIsNotHiddenBehindWalls(helper: GameTestHelper) = withConfig({
        labelThroughWalls = false
    }) {
        val named = pile(helper, 20)
        named.customName = Component.literal("Shop")
        val sent = LabelVisibility.applyDiscreteFlag(named, named.entityData.nonDefaultValues!!)
        helper.assertTrue(sent.none { it.id() == 0 }, "foreign-named item must not receive the discrete flag")
        helper.succeed()
    }

    @GameTest
    fun discreteFlagClearsWhenLabelIsRemoved(helper: GameTestHelper) = withConfig({
        labelThroughWalls = false
        labelMode = LabelMode.OVERSIZED_ONLY
    }) {
        val entity = pile(helper, 200)
        val sent = mutableListOf<Packet<*>>()
        val synchronizer = object : ServerEntity.Synchronizer {
            override fun sendToTrackingPlayers(packet: Packet<in net.minecraft.network.protocol.game.ClientGamePacketListener>) {
                sent += packet
            }

            override fun sendToTrackingPlayersAndSelf(packet: Packet<in net.minecraft.network.protocol.game.ClientGamePacketListener>) {
                sent += packet
            }

            override fun sendToTrackingPlayersFiltered(
                packet: Packet<in net.minecraft.network.protocol.game.ClientGamePacketListener>,
                filter: java.util.function.Predicate<net.minecraft.server.level.ServerPlayer>,
            ) {
                sent += packet
            }
        }
        val tracker = ServerEntity(helper.level, entity, UpdateInterval.periodic(1), false, synchronizer)

        tracker.sendPairingData(helper.makeMockServerPlayerInLevel()) { sent += it }
        helper.assertTrue(isDiscrete(sent), "oversized pile should start discrete")

        sent.clear()
        entity.item = entity.item.copyWithCount(10)
        tracker.sendChanges()
        val flags = sent.filterIsInstance<ClientboundSetEntityDataPacket>()
            .flatMap { it.packedItems() }
            .firstOrNull { it.id() == 0 }
            ?.value() as? Byte
        helper.assertTrue(
            flags != null && flags.toInt() and LabelVisibility.DISCRETE_FLAG_MASK == 0,
            "removing the label should send shared flags clearing the discrete bit, got $flags",
        )
        helper.succeed()
    }

    @GameTest
    fun despawnTicksControlsActualDespawn(helper: GameTestHelper) = withConfig({
        despawnTicks = 100
    }) {
        val shortLived = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 10))
        (shortLived as ItemEntityAccessor).dropstacker_setAge(99)
        shortLived.tick()
        helper.assertTrue(shortLived.isRemoved, "item should despawn at configured despawnTicks=100, age=${shortLived.age}")

        DropStackerConfig.despawnTicks = 12000
        DropStackerConfig.labelSettingsChanged()
        val longLived = spawnPile(helper, Vec3(4.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 10))
        (longLived as ItemEntityAccessor).dropstacker_setAge(5999)
        longLived.tick()
        helper.assertTrue(longLived.isAlive && !longLived.isRemoved, "item must survive vanilla 6000 when despawnTicks=12000")
        longLived.discard()

        DropStackerConfig.despawnTicks = 40000
        val clamped = spawnPile(helper, Vec3(6.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 10))
        helper.assertTrue(
            dev.suwizx.dropstacker.stack.ItemLifespan.despawnTicks(clamped) == DropStackerConfig.MAX_DESPAWN_TICKS,
            "despawnTicks above 16-bit short max should clamp to ${DropStackerConfig.MAX_DESPAWN_TICKS}",
        )
        clamped.discard()
        helper.succeed()
    }

    @GameTest
    fun reentrantSpawnDuringJoinNeighboursDoesNotLoseItems(helper: GameTestHelper) {
        val pos = helper.absoluteVec(Vec3(2.5, 2.0, 2.5))
        spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 100))
        var spawnedExtra = false
        val newcomer = object : ItemEntity(helper.level, pos.x + 1.0, pos.y, pos.z, ItemStack(Items.DIAMOND, 10), 0.0, 0.0, 0.0) {
            override fun onRemoval(reason: RemovalReason) {
                super.onRemoval(reason)
                if (!spawnedExtra) {
                    spawnedExtra = true
                    helper.level.addFreshEntity(ItemEntity(helper.level, pos.x + 2.0, pos.y, pos.z, ItemStack(Items.DIAMOND, 5), 0.0, 0.0, 0.0))
                }
            }
        }
        helper.level.addFreshEntity(newcomer)

        val total = aliveItems(helper).sumOf { it.item.count }
        helper.assertTrue(spawnedExtra, "re-entrant removal hook should have fired during joinNeighbours")
        helper.assertTrue(total == 115, "expected 115 total diamonds without loss, got $total")
        aliveItems(helper).forEach { it.discard() }
        helper.succeed()
    }

    @GameTest
    fun reentrantSpawnDuringMergeDoesNotThrowOrLoseItems(helper: GameTestHelper) = withConfig({
        mergeOnSpawn = false
    }) {
        val pos = helper.absoluteVec(Vec3(2.5, 2.0, 2.5))
        val pile = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 100))
        var spawnedExtra = false
        val spawner = object : ItemEntity(helper.level, pos.x + 1.0, pos.y, pos.z, ItemStack(Items.DIAMOND, 10), 0.0, 0.0, 0.0) {
            override fun onRemoval(reason: RemovalReason) {
                super.onRemoval(reason)
                if (!spawnedExtra) {
                    spawnedExtra = true
                    helper.level.addFreshEntity(ItemEntity(helper.level, pos.x + 2.0, pos.y, pos.z, ItemStack(Items.DIAMOND, 5), 0.0, 0.0, 0.0))
                }
            }
        }
        helper.level.addFreshEntity(spawner)
        spawnPile(helper, Vec3(4.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 20))

        DropStackerConfig.mergeOnSpawn = true
        StackEngine.absorbNeighbours(pile)

        val total = aliveItems(helper).sumOf { it.item.count }
        helper.assertTrue(spawnedExtra, "re-entrant removal hook should have fired")
        helper.assertTrue(total == 135, "expected 135 total diamonds without loss, got $total")
        aliveItems(helper).forEach { it.discard() }
        helper.succeed()
    }

    @GameTest
    fun itemRulesConcurrentInvalidationStaysConsistent(helper: GameTestHelper) {
        val prevBlacklist = DropStackerConfig.blacklist
        val prevWhitelist = DropStackerConfig.whitelist
        val prevOverrides = DropStackerConfig.overrides
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        var failure: Throwable? = null
        try {
            DropStackerConfig.blacklist = listOf("minecraft:cobblestone")
            DropStackerConfig.whitelist = listOf("minecraft:diamond")
            DropStackerConfig.overrides = mapOf("minecraft:diamond" to 250)
            dev.suwizx.dropstacker.config.ItemRules.invalidate()

            val invalidator = Thread {
                while (running.get()) {
                    dev.suwizx.dropstacker.config.ItemRules.invalidate()
                }
            }
            invalidator.start()
            try {
                val diamond = ItemStack(Items.DIAMOND)
                val cobble = ItemStack(Items.COBBLESTONE)
                val dirt = ItemStack(Items.DIRT)
                repeat(2000) {
                    if (!dev.suwizx.dropstacker.config.ItemRules.isStackable(diamond)) {
                        failure = AssertionError("diamond should always be stackable")
                    }
                    if (dev.suwizx.dropstacker.config.ItemRules.isStackable(cobble)) {
                        failure = AssertionError("cobblestone should always be blocked")
                    }
                    if (dev.suwizx.dropstacker.config.ItemRules.isStackable(dirt)) {
                        failure = AssertionError("dirt should always be excluded by whitelist")
                    }
                    if (dev.suwizx.dropstacker.config.ItemRules.maxStackSize(diamond) != 250) {
                        failure = AssertionError("diamond override should always be 250")
                    }
                }
            } finally {
                running.set(false)
                invalidator.join(2000)
            }
        } finally {
            DropStackerConfig.blacklist = prevBlacklist
            DropStackerConfig.whitelist = prevWhitelist
            DropStackerConfig.overrides = prevOverrides
            dev.suwizx.dropstacker.config.ItemRules.invalidate()
        }
        helper.assertTrue(failure == null, "concurrent invalidation broke ItemRules: $failure")
        helper.succeed()
    }

    @GameTest
    fun configSaveCreatesMissingParentDirAtomically(helper: GameTestHelper) {
        val prevDir = DropStackerConfig.configDir
        val tempRoot = java.nio.file.Files.createTempDirectory("dropstacker-cfg-test")
        val nestedDir = tempRoot.resolve("missing/subdir")
        try {
            DropStackerConfig.configDir = nestedDir
            DropStackerConfig.save()
            val savedFile = nestedDir.resolve("drop-stacker.json")
            helper.assertTrue(java.nio.file.Files.exists(savedFile), "save() should create missing parent directories and write drop-stacker.json")
            val leftovers = java.nio.file.Files.list(nestedDir).use { stream ->
                stream.filter { it.fileName.toString().endsWith(".tmp") }.count()
            }
            helper.assertTrue(leftovers == 0L, "save() must not leave temporary files behind, found $leftovers")
        } finally {
            DropStackerConfig.configDir = prevDir
            tempRoot.toFile().deleteRecursively()
        }
        helper.succeed()
    }

    @GameTest
    fun backoffWaitsFullIntervalAfterDoubling(helper: GameTestHelper) {
        val prevScan = DropStackerConfig.scanInterval
        val prevMaxScan = DropStackerConfig.maxScanInterval
        val prevMergeOnSpawn = DropStackerConfig.mergeOnSpawn
        try {
            DropStackerConfig.scanInterval = 5
            DropStackerConfig.maxScanInterval = 100
            DropStackerConfig.mergeOnSpawn = false

            val lonely = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 10))
            lonely.isNoGravity = true
            fun tickEntity(entity: ItemEntity) {
                entity.tickCount++
                entity.tick()
            }
            (lonely as ItemEntityAccessor).dropstacker_resetBackoff()
            repeat(5) { tickEntity(lonely) }
            val neighbour = spawnPile(helper, Vec3(3.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 5))
            neighbour.isNoGravity = true

            repeat(9) { tickEntity(lonely) }
            val mergedEarly = !neighbour.isAlive
            tickEntity(lonely)
            helper.assertTrue(!mergedEarly, "backed-off pile scanned early before waiting its doubled 10-tick backoff")
            helper.assertTrue(!neighbour.isAlive && lonely.item.count == 15, "backed-off pile should merge at tick 10 of doubled backoff, got ${lonely.item.count}")
            aliveItems(helper).forEach { it.discard() }
        } finally {
            DropStackerConfig.scanInterval = prevScan
            DropStackerConfig.maxScanInterval = prevMaxScan
            DropStackerConfig.mergeOnSpawn = prevMergeOnSpawn
        }
        helper.succeed()
    }

    /** The flag must reach the packets a real [ServerEntity] sends, both on tracking start and on later updates. */
    @GameTest
    fun discreteFlagReachesSentPackets(helper: GameTestHelper) = withConfig({
        labelThroughWalls = false
    }) {
        val labelled = pile(helper, 200)
        val sent = mutableListOf<Packet<*>>()
        val synchronizer = object : ServerEntity.Synchronizer {
            override fun sendToTrackingPlayers(packet: Packet<in net.minecraft.network.protocol.game.ClientGamePacketListener>) {
                sent += packet
            }

            override fun sendToTrackingPlayersAndSelf(packet: Packet<in net.minecraft.network.protocol.game.ClientGamePacketListener>) {
                sent += packet
            }

            override fun sendToTrackingPlayersFiltered(
                packet: Packet<in net.minecraft.network.protocol.game.ClientGamePacketListener>,
                filter: java.util.function.Predicate<net.minecraft.server.level.ServerPlayer>,
            ) {
                sent += packet
            }
        }
        val tracker = ServerEntity(helper.level, labelled, UpdateInterval.periodic(1), false, synchronizer)

        tracker.sendPairingData(helper.makeMockServerPlayerInLevel()) { sent += it }
        helper.assertTrue(isDiscrete(sent), "the pairing packet should carry the discrete flag")

        sent.clear()
        labelled.item = labelled.item.copyWithCount(150)
        tracker.sendChanges()
        helper.assertTrue(sent.any { it is ClientboundSetEntityDataPacket }, "a count change should send an entity data packet")
        helper.assertTrue(isDiscrete(sent), "the update packet should carry the discrete flag")
        helper.succeed()
    }

    /** True if some entity data packet in [packets] sets the discrete bit in the shared flags. */
    private fun isDiscrete(packets: List<Packet<*>>): Boolean = packets
        .filterIsInstance<ClientboundSetEntityDataPacket>()
        .flatMap { it.packedItems() }
        .any { it.id() == 0 && ((it.value() as Byte).toInt() and LabelVisibility.DISCRETE_FLAG_MASK) != 0 }

    /** Malformed `&` codes in a user-written format must never throw or produce an unsavable colour. */
    @GameTest
    fun malformedLabelFormatsAreTolerated(helper: GameTestHelper) = withConfig({
        showDespawnTimer = false
    }) {
        val cases = mapOf(
            "&" to "&",
            "{count}&" to "200&",
            "&#12{count}" to "&#12200",
            "&#zzzzzz{count}" to "&#zzzzzz200",
            "&q{count}" to "&q200",
            "&&{count}" to "&200",
            "{unknown}{count}" to "{unknown}200",
        )
        for ((format, expected) in cases) {
            DropStackerConfig.labelFormat = format
            val label = pile(helper, 200).customName?.string
            helper.assertTrue(label == expected, "format '$format' should give '$expected', got '$label'")
        }

        // A sign in the hex digits is not a colour: `toIntOrNull(16)` would accept it as a negative number.
        DropStackerConfig.labelFormat = "&#-1abcd{count}"
        val signed = pile(helper, 200)
        val loaded = load(helper, save(helper, signed))
        helper.assertTrue(loaded.customName?.string == "&#-1abcd200", "a signed hex value must stay plain text, got '${loaded.customName?.string}'")
        helper.succeed()
    }

    @GameTest
    fun teleportedItemMergesImmediatelyOnArrival(helper: GameTestHelper) {
        val destination = helper.absoluteVec(Vec3(2.5, 2.0, 2.5))
        val existing = spawnPile(helper, Vec3(2.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 100))
        val far = spawnPile(helper, Vec3(14.5, 2.0, 2.5), ItemStack(Items.DIAMOND, 20))

        far.teleport(TeleportTransition(helper.level, destination, Vec3.ZERO, 0f, 0f, TeleportTransition.DO_NOTHING))

        helper.assertTrue(existing.isAlive && existing.item.count == 120, "teleported item should merge immediately on arrival, got ${existing.item.count}")
        helper.assertTrue(aliveItems(helper).size == 1, "expected 1 merged pile after teleport, got ${aliveItems(helper).size}")
        aliveItems(helper).forEach { it.discard() }
        helper.succeed()
    }

    private fun pile(helper: GameTestHelper, count: Int): ItemEntity {
        val pos = helper.absoluteVec(Vec3(1.5, 2.0, 1.5))
        return ItemEntity(helper.level, pos.x, pos.y, pos.z, ItemStack(Items.DIAMOND, count))
    }

    private fun spawnPile(helper: GameTestHelper, relative: Vec3, stack: ItemStack): ItemEntity {
        val pos = helper.absoluteVec(relative)
        val entity = ItemEntity(helper.level, pos.x, pos.y, pos.z, stack, 0.0, 0.0, 0.0)
        helper.level.addFreshEntity(entity)
        return entity
    }

    /** A drop as a player throws it: with a thrower and moving. */
    private fun thrownItem(helper: GameTestHelper, relative: Vec3, stack: ItemStack): ItemEntity {
        val pos = helper.absoluteVec(relative)
        val entity = ItemEntity(helper.level, pos.x, pos.y, pos.z, stack, 0.3, 0.2, 0.0)
        entity.setThrower(helper.makeMockPlayer(GameType.SURVIVAL))
        return entity
    }

    private fun aliveItems(helper: GameTestHelper): List<ItemEntity> =
        helper.getEntities(EntityTypes.ITEM).filter { it.isAlive && !it.item.isEmpty }

    private fun itemPile(helper: GameTestHelper, stack: ItemStack): ItemEntity {
        val pos = helper.absoluteVec(Vec3(1.5, 2.0, 1.5))
        return ItemEntity(helper.level, pos.x, pos.y, pos.z, stack)
    }

    /**
     * Runs [test] with temporarily changed config. Every test body runs synchronously within one
     * tick, so other tests never observe the change.
     */
    private fun withConfig(change: DropStackerConfig.() -> Unit, test: () -> Unit) {
        val before = listOf(
            DropStackerConfig.labelMode, DropStackerConfig.labelFormat, DropStackerConfig.timerFormat,
            DropStackerConfig.labelThroughWalls, DropStackerConfig.showDespawnTimer,
            DropStackerConfig.mergeOnSpawn, DropStackerConfig.ageInheritance, DropStackerConfig.maxStackSize,
            DropStackerConfig.enabled, DropStackerConfig.despawnTicks,
        )
        try {
            DropStackerConfig.change()
            DropStackerConfig.labelSettingsChanged()
            test()
        } finally {
            DropStackerConfig.labelMode = before[0] as LabelMode
            DropStackerConfig.labelFormat = before[1] as String
            DropStackerConfig.timerFormat = before[2] as String
            DropStackerConfig.labelThroughWalls = before[3] as Boolean
            DropStackerConfig.showDespawnTimer = before[4] as Boolean
            DropStackerConfig.mergeOnSpawn = before[5] as Boolean
            DropStackerConfig.ageInheritance = before[6] as AgeInheritance
            DropStackerConfig.maxStackSize = before[7] as Int
            DropStackerConfig.enabled = before[8] as Boolean
            DropStackerConfig.despawnTicks = before[9] as Int
            DropStackerConfig.labelSettingsChanged()
        }
    }

    /** Saves [entity] the way a chunk save does, failing the test on any serialization problem. */
    private fun save(helper: GameTestHelper, entity: ItemEntity): CompoundTag {
        val problems = ProblemReporter.Collector()
        val output = TagValueOutput.createWithContext(problems, helper.level.registryAccess())
        entity.saveWithoutId(output)
        helper.assertTrue(!problems.hasAnyProblems(), "save reported problems: ${problems.treeReport}")
        return output.buildResult()
    }

    private fun load(helper: GameTestHelper, tag: CompoundTag): ItemEntity {
        val entity = ItemEntity(EntityTypes.ITEM, helper.level)
        entity.load(TagValueInput.create(ProblemReporter.DISCARDING, helper.level.registryAccess(), tag))
        return entity
    }

    private companion object {
        const val COUNT_KEY = "DropStackerCount"

        /** `Mob.pickUpItem` is protected; names are unobfuscated in 26.x, so plain reflection works. */
        val PICK_UP_ITEM = Mob::class.java
            .getDeclaredMethod("pickUpItem", ServerLevel::class.java, ItemEntity::class.java)
            .apply { isAccessible = true }

        val TRY_TO_MERGE = ItemEntity::class.java
            .getDeclaredMethod("tryToMerge", ItemEntity::class.java)
            .apply { isAccessible = true }
    }
}
