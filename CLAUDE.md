# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Commands

```bash
# Build the mod
./gradlew build

# Run the Minecraft client with the mod loaded
./gradlew runClient

# Run the Minecraft server with the mod loaded
./gradlew runServer

# Generate Minecraft sources for IDE navigation
./gradlew genSources

# NeoForge: run its gametests alone, or a client with the mod loaded
./gradlew :neoforge:runGameTestServer
./gradlew :neoforge:runClient
```

The output JAR is in `build/libs/`.

## Architecture

This is a Fabric and NeoForge mod for Minecraft 26.4 written in Kotlin that automatically stacks dropped item entities on the ground.

**Core flow:** merging is *push*-based. `ServerLevelMixin` hooks `ServerLevel.addFreshEntity` so a new drop joins a nearby pile in the tick it spawns (`StackEngine.joinNeighbours`: the newcomer is drained into the existing pile, never the other way round). `ItemEntityMixin` also runs a periodic scan as a safety net (for items that moved, or loaded from disk), with an adaptive backoff that slows idle piles down to `maxScanInterval`. All merging is server-side; a vanilla client needs no mod.

**Key files:**
- `stack/StackEngine.kt` — all merge logic; the only place that scans for neighbours
- `stack/ItemLifespan.kt` — resolves effective `despawnTicks` (clamped to `Short.MAX_VALUE - 1`), honouring NeoForge per-entity `lifespan` when the config uses the vanilla 6000-tick default
- `stack/StackLabel.kt` — compiles `labelFormat`/`timerFormat` into token arrays (`{placeholders}` and `&` codes; the default renders `[×count | m:ss]`), plus the `labelKey` change-detection scalar
- `stack/LabelVisibility.kt` — applies or clears the "discrete" flag on entity data *sent to clients* for Drop Stacker labels when `labelThroughWalls` is off; applied by `ServerEntityMixin` to pairing and update packets
- `mixin/ItemEntityMixin.kt` — tick scan, label refresh, despawn enforcement, post-portal merge, and the `isMergable`/`tryToMerge`/`mergeWithNeighbours` overrides
- `mixin/ServerLevelMixin.kt` — instant merge-on-spawn
- `mixin/EntityMixin.kt`, `HandPickupMixin.kt`, `MobPickupMixin.kt`, `HopperBlockEntityMixin.java`, `SimpleContainerMixin.kt` — make every pickup path see one vanilla-sized stack of a pile at a time (see the pickup invariant). The hopper mixin is Java because its target is static
- `mixin/ServerEntityMixin.java`, `EntityAccessor.java` — the discrete-flag hook and its static accessor (Java for the same reasons: a static accessor, and a Kotlin `@Shadow` of a final field would need an initializer)
- `accessor/ItemEntityAccessor.kt` — plain Kotlin interface (not `@Accessor`) mixed into `ItemEntity`, exposing private `age`/`pickupDelay` and the mod's per-entity state
- `config/DropStackerConfig.kt` — GSON-backed config with atomic temp-file saves and migration from the 1.0.x `scanRadiusX/Y/Z` keys
- `config/ItemRules.kt` — resolves blacklist/whitelist/overrides into an immutable volatile FastUtil snapshot once, so the scan predicate allocates nothing
- `command/DropStackerCommand.kt` — `/dropstacker`. Since 26.4, arguments must be the `net.minecraft.commands.arguments` types (`IntegerArgument`, `DoubleArgument`) and `requires` must use `Commands.hasPermission(CommandPermissionLevels...)`: Brigadier's own argument types still compile but crash when a world loads
- `DropStacker.kt` — Fabric entrypoint; sets the config dir, loads config, registers the command, invalidates `ItemRules` on datapack reload. The only file in `src/main` allowed to import Fabric classes
- `neoforge/src/main/.../neoforge/DropStackerNeoForge.kt` — the NeoForge entrypoint doing the same through NeoForge events (`TagsUpdatedEvent.ServerDataLoad`, `ItemExpireEvent`, and `ItemLifespan.entityLifespan`)

**Performance invariants** (these are the reasons the code looks the way it does — don't undo them):
- Scans stagger initial offsets by `entity.id` and schedule exact `dropstackerNextScanTick` deadlines, never bare `tickCount`, or every drop from one mob scans on the same tick.
- Never call `BuiltInRegistries.ITEM.getKey(...).toString()` in the scan predicate; use the resolved `ItemRules` snapshot.
- Use the `Level.getEntities(test, box, predicate, outList, limit)` overload with `StackEngine.withScratch` — the `getEntitiesOfClass` variant allocates a fresh `ArrayList` of every match, while `withScratch` reuses one list on the normal path and allocates a local list only on re-entrant entry.
- Merging must produce a **new** `ItemStack` and go through `setItem`. `SynchedEntityData.set` compares by equality, so mutating the tracked stack's count in place never syncs to clients. The one deliberate exception is `StackEngine.withVanillaSizedPile`, which lowers the count in place and restores it in a `finally` before the tick ends, so clients never see the temporary value and a pickup that takes nothing sends no packet.
- During periodic scans, the surviving entity is the **biggest** pile in range to avoid entity churn. After merging, the surviving pile moves to the position, velocity, and ground state of the newest item that participated in the merge (lowest `age`, then highest entity `id` on a tie, or the newly spawned drop on merge-on-spawn). Thrown items (those with a thrower) only merge once on the ground or in water, and drops only merge when their `target` is equal.
- Rebuild the label only when `StackLabel.labelKey` changes; each rebuild is a component tree plus a packet to every tracking player.

**Persistence invariant:** vanilla's disk codec for `ItemStack` only accepts counts 1–99, so `ItemEntityMixin` saves piles above 99 as a capped `Item` plus the true count under `DropStackerCount` (`StackEngine.SAVED_COUNT_KEY`), and restores it on load. Without those hooks, any pile over 99 is deleted on the next load. The network codec has no cap, so this stays server-side only. Don't remove or rename the key.

The mod's own label is saved as the entity's custom name, so `ItemEntityMixin` also writes `DropStackerLabel` (`StackEngine.SAVED_LABEL_KEY`) when the saved name is the mod's label, and re-adopts it on load. Without it a reloaded label looks like a real name: it freezes and the pile never merges again. Don't remove or rename this key either.

**Pickup invariant:** vanilla never sees a ground stack above `maxStackSize`, and several pickup paths break on one: hoppers and `SimpleContainer` (villagers, allays, piglins) trim it to the slot limit and delete the rest, dolphins/pandas/raiders hold it in a hand slot that cannot be saved above 99, and Ledger serialises pickups with the vanilla codec (1–99). So every pickup, players included, goes through `StackEngine.withVanillaSizedPile`, which shows one stack, keeps the entity alive via `EntityMixin` while it is "collecting", and puts the rest back. While it is collecting, the pile's count is the stack shown to the pickup, so `isMergeable` keeps it out of every merge: code that runs inside a pickup (advancement rewards, other mods' listeners) can spawn a drop that would otherwise join it and be overwritten. Don't pass a whole oversized pile to vanilla code.

**Source sets:** The project uses a single `src/main` common/server-side source set with no client source set. All mixins are declared in `drop-stacker.mixins.json`.

**NeoForge:** one jar per loader from one Gradle build. The `neoforge/` subproject (ModDevGradle) compiles the root's `src/main` in place, leaving out `DropStacker.kt` and `fabric.mod.json`, so shared code must stay loader-neutral (vanilla plus mixins). The NeoForge mod ID is `drop_stacker`, because NeoForge mod IDs can't contain `-`. Fabric's stays `drop-stacker`, and so does the asset namespace. No KotlinForForge build accepts 26.4, so the NeoForge jar bundles kotlin-stdlib with jarJar. Its version is read from `fabric_kotlin_version`, so bump them together. Shared code is compiled against NeoForge's patched game too, so a NeoForge signature change fails the build.

**Testing:** **run `./gradlew build` after every change** — Loom wires `runGameTest` into `check`, so it runs the Fabric server gametests headlessly and fails the build on any failing test. `./gradlew runGameTest` runs just the tests. Tests live in the separate `gametest` source set (`src/gametest/kotlin/.../gametest/DropStackerGameTests.kt`, its own `drop-stacker-gametest` mod), so none of it ships in the release jar. Add a gametest with every fix or feature; for a bug, write the test first and watch it fail. Note that since 26.3 entity type constants live in `EntityTypes`, not `EntityType`. The NeoForge gametest source set compiles the same `src/gametest/kotlin` file unchanged, against a test-only stand-in for Fabric's `@GameTest` (`neoforge/src/gametest/java/net/fabricmc/...`). `DropStackerNeoForgeGameTests` registers every annotated method with Fabric's defaults, so a new `@GameTest` runs on both loaders without extra work.

For manual testing beyond the gametests, enable RCON in `run/server.properties` and drive `./gradlew runServer` with `/summon item ...` commands. Note that a dev server with **no player connected does not tick item entities reliably** — merge-on-spawn is testable headlessly, but the periodic tick scan needs `runClient` with a player in range.

## Minecraft version

Targets Minecraft `26.4` with Java 25 (Gradle provisions the JDK 25 toolchain via the foojay resolver in `settings.gradle.kts`). The `minecraft_version` in `gradle.properties` controls which Minecraft mappings and API version Loom uses.

Mappings are **Mojang official**, not Yarn — there is no `mappings(...)` line in `build.gradle.kts`. Note `ResourceLocation` is named `Identifier` in this era, and Loom 1.19 has no `modImplementation` (intermediary is `0.0.0`, so mod deps are consumed unremapped via plain `implementation`).
