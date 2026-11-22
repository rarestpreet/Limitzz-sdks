#!/usr/bin/env bash
# Copies the server's committed OpenAPI spec into shared/ and regenerates the JS types.
# Usage: scripts/sync-openapi.sh [path-to-limitzz-server-checkout]   (default: ..)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SERVER="${1:-$ROOT/..}"
cp "$SERVER/docs/openapi.yaml" "$ROOT/shared/openapi.yaml"
(cd "$ROOT/js" && pnpm --filter @limitzz/client run generate)
echo "shared/openapi.yaml and js/packages/client/src/generated/openapi.ts updated"
