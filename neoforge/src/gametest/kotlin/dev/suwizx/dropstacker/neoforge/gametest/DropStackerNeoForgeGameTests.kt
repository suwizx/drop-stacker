package dev.suwizx.dropstacker.neoforge.gametest

import dev.suwizx.dropstacker.accessor.ItemEntityAccessor
import dev.suwizx.dropstacker.config.DropStackerConfig
import dev.suwizx.dropstacker.config.ItemRules
import dev.suwizx.dropstacker.gametest.DropStackerGameTests
import net.fabricmc.fabric.api.gametest.v1.GameTest
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.gametest.framework.FunctionGameTestInstance
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.gametest.framework.TestData
import net.minecraft.gametest.framework.TestEnvironmentDefinition
import net.minecraft.resources.Identifier
import net.minecraft.server.permissions.LevelBasedPermissionSet
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3
import net.neoforged.bus.api.IEventBus
import net.neoforged.fml.common.Mod
import net.neoforged.neoforge.event.RegisterGameTestsEvent
import net.neoforged.neoforge.registries.DeferredRegister
import java.lang.reflect.InvocationTargetException
import java.util.function.Consumer

private const val NS = "drop_stacker_gametest"
private fun id(path: String) = Identifier.fromNamespaceAndPath(NS, path)
private fun snake(name: String) = name.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()

@Mod(NS)
class DropStackerNeoForgeGameTests(modBus: IEventBus) {
    private val functions = DeferredRegister.create(BuiltInRegistries.TEST_FUNCTION, NS)
    private val merge = functions.register("two_cobblestone_drops_merge") { -> Consumer<GameTestHelper>(::twoDropsMerge) }
    private val command = functions.register("dropstacker_command_runs") { -> Consumer<GameTestHelper>(::commandRuns) }
    private val reload = functions.register("reload_refreshes_item_rules") { -> Consumer<GameTestHelper>(::reloadRefreshesItemRules) }
    private val customLifespan = functions.register("custom_lifespan_matches_label_and_despawn") { -> Consumer<GameTestHelper>(::customLifespanMatchesLabelAndDespawn) }

    /** Every @GameTest in the shared Fabric suite, keyed by its method name in snake case. */
    private val shared = DropStackerGameTests::class.java.declaredMethods
        .filter { it.isAnnotationPresent(GameTest::class.java) }
        .sortedBy { it.name }
        .map { method ->
            functions.register(snake(method.name)) { ->
                Consumer<GameTestHelper> { helper ->
                    try {
                        method.invoke(DropStackerGameTests(), helper)
                    } catch (e: InvocationTargetException) {
                        throw e.targetException
                    }
                }
            }
        }

    init {
        functions.register(modBus)
        modBus.addListener { e: RegisterGameTestsEvent ->
            val env = e.registerEnvironment(id("default"), TestEnvironmentDefinition.AllOf(listOf()))
            val data = TestData(env, id("empty"), 100, 0, true)
            e.registerTest(id("two_cobblestone_drops_merge"), FunctionGameTestInstance(merge.key!!, data))
            e.registerTest(id("dropstacker_command_runs"), FunctionGameTestInstance(command.key!!, data))
            e.registerTest(id("reload_refreshes_item_rules"), FunctionGameTestInstance(reload.key!!, TestData(env, id("empty"), 400, 0, true)))
            e.registerTest(id("custom_lifespan_matches_label_and_despawn"), FunctionGameTestInstance(customLifespan.key!!, data))
            // Fabric's @GameTest defaults: an empty structure, 20 ticks, required.
            val sharedData = TestData(env, id("empty"), 20, 0, true)
            shared.forEach { e.registerTest(it.id, FunctionGameTestInstance(it.key!!, sharedData)) }
        }
    }

    private fun twoDropsMerge(helper: GameTestHelper) {
        // 40 + 50 is over a vanilla stack, so vanilla alone would leave two entities (64 + 26).
        spawn(helper, Vec3(1.5, 2.0, 1.5), 40)
        spawn(helper, Vec3(3.5, 2.0, 3.5), 50)
        helper.succeedWhen {
            val items = helper.getEntities(EntityTypes.ITEM).filter { it.isAlive && !it.item.isEmpty }
            helper.assertTrue(items.size == 1, "expected one pile, got ${items.map { it.item }}")
            helper.assertTrue(items[0].item.`is`(Items.COBBLESTONE) && items[0].item.count == 90, "expected 90 cobblestone, got ${items[0].item}")
        }
    }

    private fun commandRuns(helper: GameTestHelper) {
        val server = helper.level.server
        val source = server.createCommandSourceStack(helper.level).withPermission(LevelBasedPermissionSet.GAMEMASTER)
        val before = DropStackerConfig.enabled
        server.commands.performPrefixedCommand(source, "dropstacker toggle")
        val flipped = DropStackerConfig.enabled
        server.commands.performPrefixedCommand(source, "dropstacker toggle")
        helper.assertTrue(flipped == !before && DropStackerConfig.enabled == before, "/dropstacker toggle did not flip the config")
        helper.succeed()
    }

    /** A datapack reload must drop the resolved rules, as Fabric's END_DATA_PACK_RELOAD hook does. */
    private fun reloadRefreshesItemRules(helper: GameTestHelper) {
        val cobblestone = ItemStack(Items.COBBLESTONE)
        val saved = DropStackerConfig.blacklist
        ItemRules.invalidate()
        helper.assertTrue(ItemRules.isStackable(cobblestone), "cobblestone should stack before the blacklist changes")
        // Changed without invalidate(): only the reload hook can make the rules see it.
        DropStackerConfig.blacklist = listOf("minecraft:cobblestone")
        helper.assertTrue(ItemRules.isStackable(cobblestone), "rules should still be the resolved ones before the reload")
        val server = helper.level.server
        server.reloadResources(server.packRepository.selectedIds)
        helper.succeedWhen {
            helper.assertTrue(!ItemRules.isStackable(cobblestone), "the reload did not refresh the item rules")
            DropStackerConfig.blacklist = saved
            ItemRules.invalidate()
        }
    }

    private fun customLifespanMatchesLabelAndDespawn(helper: GameTestHelper) {
        val pos = helper.absoluteVec(Vec3(2.5, 2.0, 2.5))
        val entity = ItemEntity(helper.level, pos.x, pos.y, pos.z, ItemStack(Items.DIAMOND, 10), 0.0, 0.0, 0.0)
        entity.lifespan = 12000
        helper.level.addFreshEntity(entity)
        (entity as ItemEntityAccessor).dropstacker_refreshLabel()
        val label = entity.customName?.string ?: ""
        helper.assertTrue(label.contains("10:00"), "label should reflect NeoForge lifespan=12000 (10:00), got '$label'")
        (entity as ItemEntityAccessor).dropstacker_setAge(5999)
        entity.tick()
        helper.assertTrue(entity.isAlive && !entity.isRemoved, "custom lifespan=12000 item should survive age 6000")
        entity.discard()
        helper.succeed()
    }

    private fun spawn(helper: GameTestHelper, relative: Vec3, count: Int) {
        val pos = helper.absoluteVec(relative)
        helper.level.addFreshEntity(ItemEntity(helper.level, pos.x, pos.y, pos.z, ItemStack(Items.COBBLESTONE, count), 0.0, 0.0, 0.0))
    }
}
