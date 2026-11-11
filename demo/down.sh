#!/usr/bin/env bash
# Stop and remove the demonstration stack, including its volumes. Only this compose project's containers are touched.
set -euo pipefail
cd "$(dirname "$0")/.."
# The cache key is required by the compose file's interpolation even to tear down; any value will do here.
GATEWAY_CACHE_KEY=unused docker compose -f deploy/compose.yaml --profile telemetry --profile events --profile console --profile scaleout --profile grants down -v --remove-orphans
