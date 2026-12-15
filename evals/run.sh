#!/usr/bin/env bash
# Compiles the real production sources (no Maven needed) and runs the concurrent load eval.
# Usage: evals/run.sh [seed] [orders]      Requires JDK 21+.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

javac -d "$OUT" $(find \
  common/src/main/java \
  matching-engine/src/main/java/com/nextrade/matching/book \
  matching-engine/src/main/java/com/nextrade/matching/MatchingService.java \
  settlement-service/src/main/java/com/nextrade/settlement/saga \
  portfolio-service/src/main/java/com/nextrade/portfolio/PortfolioProjection.java \
  evals/src -name '*.java')

java -cp "$OUT" com.nextrade.evals.ConcurrentLoadEval "$@"
