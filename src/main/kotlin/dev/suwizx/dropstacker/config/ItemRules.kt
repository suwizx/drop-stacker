package dev.suwizx.dropstacker.config

import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.tags.TagKey
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import org.slf4j.LoggerFactory

/**
 * The config's blacklist / whitelist / per-item overrides, resolved from strings to registry
 * objects exactly once.
 *
 * This exists because the previous implementation called
 * `BuiltInRegistries.ITEM.getKey(stack.item).toString()` inside the neighbour-scan predicate — a
 * String allocation for every candidate of every scan, even when the blacklist was empty. Here the
 * hot path is a reference-identity set lookup.
 *
 * Entries may be exact ids (`minecraft:elytra`) or tags (`#minecraft:shulker_boxes`). Tags are only
 * populated once the server has loaded its tag data, so resolution is deferred until first use and
 * re-run whenever the config or the server's tags change.
 */
object ItemRules {
    private val logger = LoggerFactory.getLogger("drop-stacker-rules")

    private class Snapshot(
        val blockedItems: ReferenceOpenHashSet<Item>,
        val blockedTags: List<TagKey<Item>>,
        val allowedItems: ReferenceOpenHashSet<Item>,
        val allowedTags: List<TagKey<Item>>,
        val whitelistActive: Boolean,
        val itemOverrides: Reference2IntOpenHashMap<Item>,
        val tagOverrides: List<Pair<TagKey<Item>, Int>>,
    )

    @Volatile
    private var current: Snapshot? = null

    /** Marks the resolved view stale; the next query rebuilds it. */
    fun invalidate() {
        current = null
    }

    private fun snapshot(): Snapshot = current ?: resolve().also { current = it }

    private fun resolve(): Snapshot {
        val blockedI = ReferenceOpenHashSet<Item>()
        val blockedT = ArrayList<TagKey<Item>>()
        parseInto(DropStackerConfig.blacklist, blockedI, blockedT)

        val allowedI = ReferenceOpenHashSet<Item>()
        val allowedT = ArrayList<TagKey<Item>>()
        parseInto(DropStackerConfig.whitelist, allowedI, allowedT)

        val overrideItems = Reference2IntOpenHashMap<Item>().apply { defaultReturnValue(-1) }
        val overrideTags = ArrayList<Pair<TagKey<Item>, Int>>()
        for ((key, limit) in DropStackerConfig.overrides) {
            if (limit < 1) {
                logger.warn("Ignoring override '{}': limit must be at least 1 (was {})", key, limit)
                continue
            }
            val items = ReferenceOpenHashSet<Item>()
            val tags = ArrayList<TagKey<Item>>()
            parseInto(listOf(key), items, tags)
            items.forEach { overrideItems.put(it, limit) }
            tags.forEach { overrideTags += it to limit }
        }

        return Snapshot(
            blockedItems = blockedI,
            blockedTags = blockedT,
            allowedItems = allowedI,
            allowedTags = allowedT,
            whitelistActive = allowedI.isNotEmpty() || allowedT.isNotEmpty(),
            itemOverrides = overrideItems,
            tagOverrides = overrideTags,
        )
    }

    private fun parseInto(entries: List<String>, items: MutableSet<Item>, tags: MutableList<TagKey<Item>>) {
        for (raw in entries) {
            val entry = raw.trim()
            if (entry.isEmpty()) continue

            if (entry.startsWith("#")) {
                val id = Identifier.tryParse(entry.substring(1))
                if (id == null) {
                    logger.warn("Ignoring malformed item tag '{}'", entry)
                    continue
                }
                tags += TagKey.create(Registries.ITEM, id)
            } else {
                val id = Identifier.tryParse(entry)
                if (id == null) {
                    logger.warn("Ignoring malformed item id '{}'", entry)
                    continue
                }
                val item = BuiltInRegistries.ITEM.getOptional(id).orElse(null)
                if (item == null) {
                    logger.warn("Ignoring unknown item '{}'", entry)
                    continue
                }
                items += item
            }
        }
    }

    /** True when [stack] is allowed to take part in stacking at all. */
    fun isStackable(stack: ItemStack): Boolean {
        val rules = snapshot()
        val item = stack.item

        if (rules.blockedItems.isNotEmpty() && rules.blockedItems.contains(item)) return false
        if (rules.blockedTags.isNotEmpty() && rules.blockedTags.any { stack.typeHolder().`is`(it) }) return false

        if (!rules.whitelistActive) return true
        if (rules.allowedItems.isNotEmpty() && rules.allowedItems.contains(item)) return true
        return rules.allowedTags.isNotEmpty() && rules.allowedTags.any { stack.typeHolder().`is`(it) }
    }

    /** The maximum count [stack] may be stacked to, honouring per-item overrides. */
    fun maxStackSize(stack: ItemStack): Int {
        val rules = snapshot()

        if (rules.itemOverrides.isNotEmpty()) {
            val override = rules.itemOverrides.getInt(stack.item)
            if (override > 0) return override
        }
        if (rules.tagOverrides.isNotEmpty()) {
            for ((tag, limit) in rules.tagOverrides) {
                if (stack.typeHolder().`is`(tag)) return limit
            }
        }
        return DropStackerConfig.maxStackSize
    }
}
