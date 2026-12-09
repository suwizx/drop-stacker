---
name: verify-item-conservation
description: Model-check that drop-stacker never loses or duplicates items when piles merge, get picked up, or save and load. Use after any change to StackEngine (absorbNeighbours, joinNeighbours, drain, withVanillaSizedPile, returnOverflow), EntityMixin, HandPickupMixin, HopperBlockEntityMixin, ServerLevelMixin, or the save/load hooks in ItemEntityMixin, or when asked to verify item conservation.
---

# Verify item conservation

`PileConservation.tla` is a TLA+ model of drop-stacker's merge and pickup code. TLC checks every order of drops, tick scans, pickups and chunk saves within small bounds.

## What it checks

- **ItemsNeverLost.** Once no pickup is running, items on the ground plus items picked up are at least the items dropped. Harm if broken: a player's drops silently vanish.
- **ItemsNeverDuplicated.** The same total is at most the items dropped. Harm if broken: an item duplication exploit.
- **PickupSeesOneStack.** Vanilla pickup code is never shown more than one vanilla stack. Harm if broken: hoppers and containers trim the excess away, hand slots above 99 can't be saved, and Ledger fails to log the pickup.

## Does your change touch it?

Each model action points to the code it stands for. If you changed any function in this table, the model may be stale. Read the matching action before you trust a pass.

| Code | Model |
| --- | --- |
| `StackEngine.isMergeable` | `Mergeable` (only count, liveness and `Max`. Names, delays, age, thrower and `isSameItemSameComponents` are abstracted away) |
| `StackEngine.drain` | `Drain` |
| `StackEngine.joinNeighbours` | `JoinLoop`, `SpawnResults` |
| `StackEngine.absorbNeighbours` | `Biggest`, `AbsorbLoop`, `Absorb`, `TickScan` |
| `Level.getEntities` with `maxMergePerPass` | `InRange`, `Scan` |
| `StackEngine.withVanillaSizedPile` entry | `PickupStarts` |
| `StackEngine.returnOverflow` (entity not removed) | `PickupEnds` |
| `EntityMixin.dropstackerKeepCollectedPile` | `Discard` |
| `ServerLevelMixin.dropstackerOnAddFreshEntity` | `ItemDropped`, `DropDuringPickup` |
| `ItemEntityMixin.dropstackerOnTick` | `TickScan` |
| `ItemEntityMixin.dropstackerPlayerTakesOneStack` + vanilla `ItemEntity.playerTouch` | `PlayerTakes`, `PlayerTouchReturns` |
| `HopperBlockEntityMixin` + vanilla `HopperBlockEntity.addItem` | `HopperTakes` |
| `HandPickupMixin` + vanilla `Dolphin`/`Panda`/`Raider.pickUpItem` | `HandMobTakes` |
| `ItemEntityMixin.dropstackerCapSavedStack`, `dropstackerOnSave`, `dropstackerOnLoad` | `SaveAndLoad` |

**Sync commit: `b4b6d5b`.** The model was last confirmed to describe the code in the table at this commit. To see whether the covered code has moved since then, run:

```bash
git diff b4b6d5b -- src/main/kotlin/dev/suwizx/dropstacker/stack/StackEngine.kt src/main/kotlin/dev/suwizx/dropstacker/mixin src/main/java/dev/suwizx/dropstacker/mixin
```

Move the sync commit forward only after you have read every changed function against its action and updated the model to match.

**After a Minecraft version bump**, the vanilla half of the table may have moved even when no mod file did. Build the old and new versions once each, so Loom caches both game jars, then run:

```bash
.claude/skills/verify-item-conservation/vanilla-diff.sh 26.4 <new version>
```

It compares the bytecode of every vanilla method the mod hooks or the model abstracts (`playerTouch`, `HopperBlockEntity.addItem`, the `pickUpItem` overrides, `addFreshEntity`, `discard`, and others). `same` on every line means the model still describes vanilla. A `CHANGED` method prints its diff, so read it against the model action that stands for it. Last confirmed: Minecraft 26.4, byte-identical to 26.3.

## Run it

```bash
.claude/skills/verify-item-conservation/check.sh NoReentry
.claude/skills/verify-item-conservation/check.sh
.claude/skills/verify-item-conservation/mutants.sh
```

- `check.sh NoReentry` covers every path except a drop spawning in the middle of a player pickup. It must pass (exit 0, about 620k states, a few seconds).
- `check.sh` with no argument runs the full model (`PileConservation.cfg`). Until finding F1 below is fixed, it fails ItemsNeverLost (exit 12) with F1's trace. Any other failure is new.
- `mutants.sh` breaks the model four ways, mirroring a dropped `tookAll` branch, a missing `DropStackerCount` write, no count lowering in `withVanillaSizedPile`, and no `EntityMixin`. It confirms that each break is caught. Run it after editing the model, so a model that can no longer fail doesn't pass silently.

The first run downloads TLC 1.7.4 (`tla2tools.jar`, checksum-verified) into `~/.cache/drop-stacker/`. Set `TLA2TOOLS` to use another copy, and `TLC_WORKERS=1` for a deterministic shortest trace.

## Read the result

Read every result with the pstack `/statechart` skill. Give it `PileConservation.tla`, the config, and `view.mjs` from this folder as the view. It tells each violation as its shortest path in plain words, such as "a player touches pile 1" or "returnOverflow puts the held-back items back".

When a rule breaks, decide whether the code or the model is wrong. Replay the path against the real code as a gametest in `src/gametest/kotlin/dev/suwizx/dropstacker/gametest/DropStackerGameTests.kt`, one model action per step, and run `./gradlew runGameTest`.

- The gametest fails the same way: it's a real bug. Report it with the path. Don't weaken an invariant or the model to make it pass, and don't change product code unless the user asks.
- The gametest passes: the model allows something the code can't do. Find the action that over-approximates and tighten it to match the code. Then rerun `mutants.sh`.

## Known finding

**F1: a drop that joins a pile mid-pickup is deleted.**

1. A pile holds more than one stack, for example 100 cobblestone.
2. A player touches it. `withVanillaSizedPile` shows 64 and holds back 36.
3. The player's inventory takes all 64. `discard()` is cancelled, and vanilla `setCount(i)` puts the count back to 64.
4. Still inside `playerTouch`, `onItemPickup` or `awardStat` runs listener code that spawns a drop of the same item. Advancement reward functions and other mods' listeners run synchronously here. The drop joins the pile through `joinNeighbours`, because the pile is alive and below `Max`. The pile is now 74.
5. The `tookAll` branch of `returnOverflow` sets the pile to 36. The 10 items that joined are gone.

A gametest that replays these steps against the real code got 64 held plus 36 on the ground, against 110 dropped. A likely fix is to treat a collecting pile as not mergeable in `isMergeable`, so the drop forms its own pile. `ItemsNeverLost` in the full config turns green once F1 is fixed. Then delete this section and make the full config the one that must pass.

## Scope

The check is exhaustive within the bounds in the `.cfg` files: 4 entities, vanilla stack size 2, pile ceiling 4, save cap 3, 7 items, scan limit 3. A bug that needs more entities or bigger numbers than that is out of reach. These parts are not modelled:

- Positions, item types, components, pickup targets, names, pickup delay and age. Merging is allowed between any two live piles, which is more permissive than the real code.
- `returnOverflow`'s branch for an entity removed by something other than `discard()`, such as `/kill` during a pickup.
- Nested pickups of the same pile, and pickups of other piles during a pickup.
- `SimpleContainer` pickups (villagers, allays, piglins). They are not wrapped in `withVanillaSizedPile`, and the `simpleContainerSplitsOversizedStack` gametest covers `SimpleContainerMixin`.
- Vanilla's own `tryToMerge` callers, the label, despawn, and lowering `Max` while large piles exist.
- Changes to a stack in place while a mob's hand holds the same instance. The model tracks whether the entity still holds the `pile` instance (`same`), but not what the mob holds.

## Updating the model for an intended change

1. Edit the action that mirrors the changed code, keeping it step-for-step with the Kotlin.
2. Run `check.sh NoReentry`, `check.sh`, and `mutants.sh`.
3. Add a mutant to `mutants.sh` when the change adds a guard that conservation depends on.
4. Move the sync commit above to the commit you checked.
