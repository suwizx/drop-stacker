--------------------------- MODULE PileConservation ---------------------------
(* Item conservation for drop-stacker's merge and pickup code.                 *)
(*                                                                            *)
(* One item type, one pickup target, positions abstracted: any live pile may   *)
(* be in range of any other, in any scan order. Each action names the Kotlin   *)
(* it models. Code paths that run synchronously are one atomic step, except a  *)
(* pickup, which is split at the points where re-entrant code can run.         *)

EXTENDS Naturals, FiniteSets, Sequences

CONSTANTS
    Ids,        \* item entity slots
    Cap,        \* vanilla ItemStack.maxStackSize: what a pickup may be shown
    Max,        \* StackEngine.effectiveMax: the configured pile ceiling
    SaveCap,    \* Item.ABSOLUTE_MAX_STACK_SIZE (99): the disk codec's ceiling
    MaxItems,   \* bound on items dropped in one behaviour
    MaxMergePerPass, \* DropStackerConfig.maxMergePerPass: the getEntities limit
    Reentry     \* TRUE: a new drop may spawn while a player pickup is running

ASSUME Cap < Max /\ Cap < SaveCap

VARIABLES
    cnt,        \* cnt[i]: count of entity i's current ItemStack
    st,         \* st[i]: "none" | "alive" | "discarded"
    same,       \* same[i]: entity i still holds the `pile` instance withVanillaSizedPile read
    pk,         \* the running pickup, if any (withVanillaSizedPile + the vanilla pickup)
    collected,  \* items moved into inventories, hoppers and mob hands
    spawned     \* items dropped into the world

vars == <<cnt, st, same, pk, collected, spawned>>

Min(a, b) == IF a < b THEN a ELSE b

Idle == [active |-> FALSE, e |-> 0, kind |-> "none", pc |-> "none",
         wrapped |-> FALSE, shown |-> 0, overflow |-> 0, flag |-> FALSE]

(* --- a world value, so a whole merge pass can be folded over it ---------- *)

W == [cnt |-> cnt, st |-> st, same |-> same, flag |-> pk.flag]

\* The entity whose discard() EntityMixin cancels: the one being collected.
Collecting == IF pk.active /\ pk.wrapped THEN pk.e ELSE 0

SetW(w) == cnt' = w.cnt /\ st' = w.st /\ same' = w.same

\* Entity.discard(), with EntityMixin.dropstackerKeepCollectedPile.
Discard(w, e, c) ==
    IF e = c THEN [w EXCEPT !.flag = TRUE]
    ELSE [w EXCEPT !.st[e] = "discarded"]

\* StackEngine.isMergeable, reduced to what can change here.
Mergeable(w, e) == w.st[e] = "alive" /\ w.cnt[e] > 0 /\ w.cnt[e] < Max

\* StackEngine.drain: takes from `other`, never writes the host's count.
Drain(w, other, wanted, c) ==
    LET t == Min(w.cnt[other], wanted)
        rem == w.cnt[other] - t
    IN  IF t <= 0 THEN [w |-> w, taken |-> 0]
        ELSE IF rem <= 0 THEN [w |-> Discard(w, other, c), taken |-> t]
        ELSE [w |-> [w EXCEPT !.cnt[other] = rem, !.same[other] = FALSE], taken |-> t]

\* Which live entities are in range of `e` (any subset), in Level.getEntities order (any order).
Orders(S) == {f \in [1..Cardinality(S) -> S] :
                \A i, j \in 1..Cardinality(S) : i # j => f[i] # f[j]}
InRange(w, e) == UNION {Orders(S) : S \in SUBSET {o \in Ids \ {e} : w.st[o] = "alive"}}

\* Level.getEntities with the isMergeable predicate and the maxMergePerPass limit.
Scan(w, order) ==
    LET hits == SelectSeq(order, LAMBDA x : Mergeable(w, x))
    IN  SubSeq(hits, 1, Min(MaxMergePerPass, Len(hits)))

\* StackEngine.joinNeighbours, the loop over existing piles.
RECURSIVE JoinLoop(_, _, _, _)
JoinLoop(w, n, s, c) ==
    IF s = <<>> \/ w.st[n] # "alive" THEN w
    ELSE LET p == Head(s)
             r == Drain(w, n, Max - w.cnt[p], c)
         IN  IF r.taken <= 0 THEN JoinLoop(w, n, Tail(s), c)
             ELSE JoinLoop([r.w EXCEPT !.cnt[p] = w.cnt[p] + r.taken, !.same[p] = FALSE],
                           n, Tail(s), c)

\* StackEngine.absorbNeighbours: the biggest pile in range receives.
RECURSIVE Biggest(_, _, _)
Biggest(w, r, s) ==
    IF s = <<>> THEN r
    ELSE Biggest(w, IF w.cnt[Head(s)] > w.cnt[r] THEN Head(s) ELSE r, Tail(s))

RECURSIVE AbsorbLoop(_, _, _, _)
AbsorbLoop(w, lst, pending, c) ==
    IF lst = <<>> \/ pending >= Max THEN [w |-> w, pending |-> pending]
    ELSE LET r == Drain(w, Head(lst), Max - pending, c)
         IN  AbsorbLoop(r.w, Tail(lst), pending + r.taken, c)

Absorb(w, h, s, c) ==
    IF ~Mergeable(w, h) THEN w
    ELSE LET rcv == Biggest(w, h, s)
             lst == IF rcv = h THEN s ELSE Append(SelectSeq(s, LAMBDA x : x # rcv), h)
             res == AbsorbLoop(w, lst, w.cnt[rcv], c)
         IN  IF res.pending = w.cnt[rcv] THEN w
             ELSE [res.w EXCEPT !.cnt[rcv] = res.pending, !.same[rcv] = FALSE]

\* ServerLevel.addFreshEntity of a new drop, then ServerLevelMixin -> joinNeighbours, whose
\* absorbNeighbours call scans the same box, so both scans share one range and order.
SpawnResults(w0, i, n, c) ==
    LET w1 == [w0 EXCEPT !.st[i] = "alive", !.cnt[i] = n, !.same[i] = TRUE]
    IN  { LET j == JoinLoop(w1, i, Scan(w1, order), c)
          IN  IF j.st[i] = "alive" THEN Absorb(j, i, Scan(j, order), c) ELSE j
        : order \in InRange(w1, i) }

Free == {i \in Ids : st[i] = "none"}

Ground == LET f[S \in SUBSET Ids] ==
                IF S = {} THEN 0
                ELSE LET x == CHOOSE x \in S : TRUE
                     IN  (IF st[x] = "alive" THEN cnt[x] ELSE 0) + f[S \ {x}]
          IN  f[Ids]

(* --- actions ------------------------------------------------------------- *)

Init ==
    /\ cnt = [i \in Ids |-> 0]
    /\ st = [i \in Ids |-> "none"]
    /\ same = [i \in Ids |-> TRUE]
    /\ pk = Idle
    /\ collected = 0
    /\ spawned = 0

\* A mob or block drop lands: addFreshEntity -> joinNeighbours.
ItemDropped(n) ==
    /\ ~pk.active
    /\ spawned + n <= MaxItems
    /\ Free # {}
    /\ \E i \in Free : \E w \in SpawnResults(W, i, n, 0) : SetW(w)
    /\ spawned' = spawned + n
    /\ UNCHANGED <<pk, collected>>

\* ItemEntityMixin.dropstackerOnTick -> absorbNeighbours.
TickScan(e) ==
    /\ ~pk.active
    /\ Mergeable(W, e)
    /\ \E order \in InRange(W, e) : SetW(Absorb(W, e, Scan(W, order), 0))
    /\ UNCHANGED <<pk, collected, spawned>>

\* Chunk save then load: dropstackerCapSavedStack, dropstackerOnSave, dropstackerOnLoad.
SaveAndLoad(e) ==
    /\ ~pk.active
    /\ st[e] = "alive" /\ cnt[e] > 0
    /\ LET saved == Min(cnt[e], SaveCap)
           key == IF cnt[e] > SaveCap THEN cnt[e] ELSE 0
           loaded == IF saved = SaveCap /\ key > saved THEN key ELSE saved
       IN  cnt' = [cnt EXCEPT ![e] = loaded]
    /\ same' = [same EXCEPT ![e] = FALSE]
    /\ UNCHANGED <<st, pk, collected, spawned>>

\* StackEngine.withVanillaSizedPile, entry. kind: "player" (ItemEntityMixin.playerTouch),
\* "hopper" (HopperBlockEntityMixin), "handmob" (HandPickupMixin: dolphin, panda, raider).
PickupStarts(e, kind) ==
    /\ ~pk.active
    /\ st[e] = "alive" /\ cnt[e] > 0
    /\ same' = [same EXCEPT ![e] = TRUE]
    /\ IF cnt[e] > Cap
       THEN /\ cnt' = [cnt EXCEPT ![e] = Cap]
            /\ pk' = [active |-> TRUE, e |-> e, kind |-> kind, pc |-> "take", wrapped |-> TRUE,
                      shown |-> Cap, overflow |-> cnt[e] - Cap, flag |-> FALSE]
       ELSE /\ UNCHANGED cnt
            /\ pk' = [active |-> TRUE, e |-> e, kind |-> kind, pc |-> "take", wrapped |-> FALSE,
                      shown |-> cnt[e], overflow |-> 0, flag |-> FALSE]
    /\ UNCHANGED <<st, collected, spawned>>

\* Vanilla ItemEntity.playerTouch: Inventory.add shrinks the stack in place; if it emptied,
\* discard() and setCount(i) put the count back on the (kept) entity.
PlayerTakes(k) ==
    LET e == pk.e IN
    /\ pk.active /\ pk.pc = "take" /\ pk.kind = "player"
    /\ k \in 0..cnt[e]
    /\ collected' = collected + k
    /\ IF k = 0 THEN SetW(W) /\ pk' = [pk EXCEPT !.pc = "done"]
       ELSE IF k = cnt[e]
       THEN LET w == Discard(W, e, Collecting)
            IN  SetW(w) /\ pk' = [pk EXCEPT !.pc = "window", !.flag = w.flag]
       ELSE /\ cnt' = [cnt EXCEPT ![e] = cnt[e] - k]
            /\ UNCHANGED <<st, same>>
            /\ pk' = [pk EXCEPT !.pc = "window"]
    /\ UNCHANGED spawned

\* Vanilla HopperBlockEntity.addItem: copies, inserts, then setItem(rest) or setItem(EMPTY) + discard().
HopperTakes(k) ==
    LET e == pk.e IN
    /\ pk.active /\ pk.pc = "take" /\ pk.kind = "hopper"
    /\ k \in 0..cnt[e]
    /\ collected' = collected + k
    /\ LET w0 == [W EXCEPT !.cnt[e] = cnt[e] - k, !.same[e] = FALSE]
           w == IF k = cnt[e] THEN Discard(w0, e, Collecting) ELSE w0
       IN  SetW(w) /\ pk' = [pk EXCEPT !.pc = "done", !.flag = w.flag]
    /\ UNCHANGED spawned

\* Vanilla Dolphin/Panda/Raider.pickUpItem: the whole shown stack goes into a hand, then discard().
HandMobTakes(all) ==
    LET e == pk.e IN
    /\ pk.active /\ pk.pc = "take" /\ pk.kind = "handmob"
    /\ IF all
       THEN LET w == Discard(W, e, Collecting)
            IN  SetW(w) /\ collected' = collected + cnt[e]
                /\ pk' = [pk EXCEPT !.pc = "done", !.flag = w.flag]
       ELSE SetW(W) /\ UNCHANGED collected /\ pk' = [pk EXCEPT !.pc = "done"]
    /\ UNCHANGED spawned

\* After the take, playerTouch calls awardStat and onItemPickup. Advancement rewards (functions)
\* and other mods' listeners run there, synchronously, and can spawn a drop: addFreshEntity ->
\* joinNeighbours while the pile is still collecting.
DropDuringPickup(n) ==
    /\ Reentry
    /\ pk.active /\ pk.pc = "window"
    /\ spawned + n <= MaxItems
    /\ Free # {}
    /\ \E i \in Free : \E w \in SpawnResults(W, i, n, Collecting) :
          SetW(w) /\ pk' = [pk EXCEPT !.flag = w.flag]
    /\ spawned' = spawned + n
    /\ UNCHANGED collected

PlayerTouchReturns ==
    /\ pk.active /\ pk.pc = "window"
    /\ pk' = [pk EXCEPT !.pc = "done"]
    /\ UNCHANGED <<cnt, st, same, collected, spawned>>

\* withVanillaSizedPile's finally block: StackEngine.returnOverflow, entity not removed.
PickupEnds ==
    LET e == pk.e IN
    /\ pk.active /\ pk.pc = "done"
    /\ IF ~pk.wrapped THEN UNCHANGED <<cnt, same>>
       ELSE IF pk.flag
       THEN cnt' = [cnt EXCEPT ![e] = pk.overflow] /\ same' = [same EXCEPT ![e] = FALSE]
       ELSE IF same[e] /\ cnt[e] = pk.shown
       THEN cnt' = [cnt EXCEPT ![e] = pk.shown + pk.overflow] /\ UNCHANGED same
       ELSE cnt' = [cnt EXCEPT ![e] = cnt[e] + pk.overflow] /\ same' = [same EXCEPT ![e] = FALSE]
    /\ pk' = Idle
    /\ UNCHANGED <<st, collected, spawned>>

Next ==
    \/ \E n \in 1..Cap : ItemDropped(n)
    \/ \E e \in Ids : TickScan(e)
    \/ \E e \in Ids : SaveAndLoad(e)
    \/ \E e \in Ids, kind \in {"player", "hopper", "handmob"} : PickupStarts(e, kind)
    \/ \E k \in 0..Max : PlayerTakes(k)
    \/ \E k \in 0..Max : HopperTakes(k)
    \/ \E all \in BOOLEAN : HandMobTakes(all)
    \/ \E n \in 1..Cap : DropDuringPickup(n)
    \/ PlayerTouchReturns
    \/ PickupEnds

Spec == Init /\ [][Next]_vars

(* --- properties ---------------------------------------------------------- *)

TypeOK ==
    /\ cnt \in [Ids -> Nat]
    /\ st \in [Ids -> {"none", "alive", "discarded"}]
    /\ ~pk.active => pk = Idle

\* No item is lost or duplicated: once no pickup is running, what lies on the ground plus
\* what was picked up equals what was dropped.
ItemsNeverLost == ~pk.active => Ground + collected >= spawned
ItemsNeverDuplicated == ~pk.active => Ground + collected <= spawned

\* Vanilla pickup code is never shown more than one vanilla stack.
PickupSeesOneStack == (pk.active /\ pk.pc = "take") => cnt[pk.e] <= Cap

=============================================================================
