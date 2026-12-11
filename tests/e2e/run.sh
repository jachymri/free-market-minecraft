#!/bin/sh
# Builds the plugin, starts a fresh test server, runs the bot tests, then deletes the server.
cd "$(dirname "$0")" || exit 1
docker volume create coin-e2e-m2 >/dev/null
docker compose up --build --abort-on-container-exit --exit-code-from runner runner
code=$?
echo "--- server: disconnects and errors"
docker compose logs mc 2>&1 | grep -iE "lost connection|kicked|exception|error" | grep -v "RCON" | tail -40
docker compose down -v --remove-orphans >/dev/null 2>&1
exit $code
