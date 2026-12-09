// Plain-English labels for /statechart runs of PileConservation.tla.
const ids = (v) => Object.keys(v.cnt);
const ground = (v) => ids(v).reduce((sum, i) => sum + (v.st[i] === "alive" ? v.cnt[i] : 0), 0);

const phase = (v) => {
  if (!v.pk.active) return "No pickup running";
  return {
    take: `Pile ${v.pk.e} shows a pickup ${v.pk.shown}, holds back ${v.pk.overflow}`,
    window: `Pickup took its share, playerTouch still running`,
    done: `Vanilla pickup returned`,
  }[v.pk.pc];
};

export const title = "Items on the ground and picked up, across merges and pickups";

export const state = (v) =>
  `${phase(v)} · ground ${ground(v)}, picked up ${v.collected}, dropped ${v.spawned}`;

export const group = (v) => (v.pk.active ? "pickup" : "idle");
export const colors = { pickup: "orange", idle: "blue" };

const kind = { player: "a player", hopper: "a hopper", handmob: "a dolphin, panda or raider" };

export const step = (action, from, to) => {
  const took = to.collected - from.collected;
  if (action.startsWith("ItemDropped")) return `${to.spawned - from.spawned} item(s) drop and join nearby piles`;
  if (action.startsWith("TickScan")) return "a pile's tick scan absorbs its neighbours";
  if (action.startsWith("SaveAndLoad")) return "the chunk saves and loads";
  if (action.startsWith("PickupStarts")) return `${kind[to.pk.kind]} touches pile ${to.pk.e}`;
  if (action.startsWith("PlayerTakes")) return `the player's inventory takes ${took}`;
  if (action.startsWith("HopperTakes")) return `the hopper takes ${took}`;
  if (action.startsWith("HandMobTakes")) return `the mob takes ${took} into its hand`;
  if (action.startsWith("DropDuringPickup"))
    return `reward code spawns ${to.spawned - from.spawned} item(s), which join the pile being picked up`;
  if (action.startsWith("PlayerTouchReturns")) return "playerTouch returns";
  if (action.startsWith("PickupEnds")) return "returnOverflow puts the held-back items back";
  return action;
};
