#!/usr/bin/env bash
# Diffs the bytecode of the vanilla methods drop-stacker hooks or models, between two game jars.
# Usage: vanilla-diff.sh OLD_VERSION NEW_VERSION   (e.g. 26.3 26.4)
#        vanilla-diff.sh neoforge                   (vanilla vs NeoForge's patched game, same version)
# Both versions must have been built once, so Loom (and ModDevGradle, for neoforge) cached the jars.
# Exit 0: every method is byte-identical. Exit 1: something changed or is missing.
root="$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
jar() { ls "$root"/.gradle/loom-cache/minecraftMaven/net/minecraft/minecraft-common-*/"$1"/minecraft-common-*-"$1".jar 2>/dev/null | head -1; }
if [ "$1" == "neoforge" ]; then
  mc="$(sed -n 's/^minecraft_version=//p' "$root/gradle.properties")"
  nf="$(sed -n 's/^neoforge_version=//p' "$root/gradle.properties")"
  old="$(jar "$mc")"; new="$root/neoforge/build/moddev/artifacts/minecraft-patched-$nf.jar"
  [ -n "$old" ] || { echo "no cached game jar for $mc: run ./gradlew build first"; exit 2; }
  [ -f "$new" ] || { echo "no NeoForge patched jar for $nf: run ./gradlew build first"; exit 2; }
else
  old="$(jar "$1")"; new="$(jar "$2")"
  [ -n "$old" ] || { echo "no cached game jar for $1: build that version once first"; exit 2; }
  [ -n "$new" ] || { echo "no cached game jar for $2: build that version once first"; exit 2; }
fi
targets=(
  "net.minecraft.world.entity.item.ItemEntity playerTouch"
  "net.minecraft.world.entity.item.ItemEntity setItem"
  "net.minecraft.world.entity.item.ItemEntity isMergable"
  "net.minecraft.world.entity.item.ItemEntity tryToMerge"
  "net.minecraft.world.entity.item.ItemEntity mergeWithNeighbours"
  "net.minecraft.world.entity.item.ItemEntity addAdditionalSaveData"
  "net.minecraft.world.entity.item.ItemEntity readAdditionalSaveData"
  "net.minecraft.world.entity.item.ItemEntity tick"
  "net.minecraft.world.level.block.entity.HopperBlockEntity addItem"
  "net.minecraft.world.entity.animal.dolphin.Dolphin pickUpItem"
  "net.minecraft.world.entity.animal.panda.Panda pickUpItem"
  "net.minecraft.world.entity.raid.Raider pickUpItem"
  "net.minecraft.world.entity.npc.InventoryCarrier pickUpItem"
  "net.minecraft.world.SimpleContainer addItem"
  "net.minecraft.server.level.ServerLevel addFreshEntity"
  "net.minecraft.world.entity.Entity discard"
)
body() { # jar class method -> normalized bytecode of every overload
  javap -c -p -cp "$1" "$2" 2>/dev/null | awk -v m="$3" '
    /^  [a-z].*\(.*\);$/ || /^  [a-z].*\(.*\) throws/ { p = ($0 ~ (" " m "\\(")) }
    p' | sed -E 's/#[0-9]+(, *[0-9]+)? */# /g'
}
# NeoForge recompiles the game from decompiled source, so jump offsets and branch layout differ even in
# methods it never patched. There, compare what each method calls and touches instead of its bytecode.
refs() { body "$@" | grep -oE '// (Method|Field|InterfaceMethod) [^ ]+' | sort -u; }
[ "$1" == "neoforge" ] && view=refs || view=body
changed=0
for t in "${targets[@]}"; do
  read -r cls m <<<"$t"
  a="$($view "$old" "$cls" "$m")"; b="$($view "$new" "$cls" "$m")"
  if [ -z "$a$b" ]; then echo "MISSING   $cls.$m"; changed=1
  elif [ "$a" == "$b" ]; then echo "same      $cls.$m"
  else echo "CHANGED   $cls.$m"; diff <(echo "$a") <(echo "$b") | head -40; changed=1; fi
done
exit $changed
