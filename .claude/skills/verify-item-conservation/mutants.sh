#!/usr/bin/env bash
# Proves the check can fail: each mutant breaks the model the way a plausible code change would
# break StackEngine/ItemEntityMixin/EntityMixin, and PileConservation.cfg must then report a violation.
# Exit 0 only if every mutant is caught and the unmutated model passes.
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"

# name | invariant expected to break | perl substitution on PileConservation.tla
mutants=(
  "returnOverflow loses its tookAll branch|ItemsNeverDuplicated|s/ELSE IF pk\.flag\n/ELSE IF FALSE\n/"
  "onSave stops writing DropStackerCount|ItemsNeverLost|s/key == IF cnt\[e\] > SaveCap THEN cnt\[e\] ELSE 0/key == 0/"
  "withVanillaSizedPile stops lowering the count|PickupSeesOneStack|s/THEN \/\\\\ cnt' = \[cnt EXCEPT !\[e\] = Cap\]/THEN \/\\\\ UNCHANGED cnt/"
  "EntityMixin stops cancelling discard()|ItemsNeverLost|s/IF e = c THEN \[w EXCEPT !\.flag = TRUE\]/IF FALSE THEN w/"
  "isMergeable lets a pile mid-pickup merge|ItemsNeverLost|s/Mergeable\(w, e, c\) == e # c \/\\\\ /Mergeable(w, e, c) == /"
)

fail=0
"$here/check.sh" PileConservation >/dev/null 2>&1 || { echo "FAIL baseline: PileConservation does not pass unmutated"; fail=1; }

for m in "${mutants[@]}"; do
  IFS='|' read -r name inv sub <<<"$m"
  tmp="$(mktemp -d)"
  cp "$here"/check.sh "$here"/PileConservation.cfg "$tmp/"
  perl -0pe "$sub" "$here/PileConservation.tla" > "$tmp/PileConservation.tla"
  if cmp -s "$here/PileConservation.tla" "$tmp/PileConservation.tla"; then
    echo "FAIL $name: substitution matched nothing"; fail=1; rm -rf "$tmp"; continue
  fi
  out="$("$tmp/check.sh" PileConservation 2>&1)"
  if grep -q "Invariant $inv is violated" <<<"$out"; then echo "caught  $name ($inv)"
  else echo "MISSED  $name (expected $inv)"; fail=1; fi
  rm -rf "$tmp"
done
exit $fail
