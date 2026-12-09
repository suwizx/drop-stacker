#!/usr/bin/env bash
# Model-checks PileConservation.tla with TLC.
# Usage: check.sh [CONFIG] [extra TLC args]   CONFIG: PileConservation (default) or NoReentry
# Exit 0: every invariant holds. Exit 12: an invariant broke (TLC prints the trace).
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
cfg="${1:-PileConservation}"
[ $# -gt 0 ] && shift
version=1.7.4
sha=936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88
jar="${TLA2TOOLS:-$HOME/.cache/drop-stacker/tla2tools-$version.jar}"

if [ ! -f "$jar" ]; then
  mkdir -p "$(dirname "$jar")"
  curl -fsSL -o "$jar.part" "https://github.com/tlaplus/tlaplus/releases/download/v$version/tla2tools.jar"
  echo "$sha  $jar.part" | shasum -a 256 -c - >/dev/null
  mv "$jar.part" "$jar"
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cp "$here/PileConservation.tla" "$here/$cfg.cfg" "$work/"
cd "$work"
"${JAVA:-java}" -XX:+UseParallelGC -cp "$jar" tlc2.TLC -workers "${TLC_WORKERS:-auto}" -deadlock -cleanup \
  -config "$cfg.cfg" "$@" PileConservation.tla
