#!/bin/bash
# Tests quarkus-mcp-oauth. Needs Docker, Java 21, Maven and curl; uses its own temporary databases.
#
#   ./run-tests.sh          the automatic tests, then the same calls an AI app makes, against the running test app
#   ./run-tests.sh serve    starts the test app and keeps it running, to connect a real AI app to it
set -u
cd "$(dirname "$0")" || exit 1

BASE=http://localhost:4010
LOG=$PWD/target/test-app.log
APP=
FAILED=0

stop_app() {
  [ -n "$APP" ] || return
  kill "$APP" 2>/dev/null
  wait "$APP" 2>/dev/null
  APP=
}
trap stop_app EXIT
trap 'exit 130' INT TERM

start_app() {
  if curl -s -o /dev/null "$BASE/"; then
    echo "Port 4010 is already in use. Stop that program first."
    exit 1
  fi
  echo "Starting the test app (log: $LOG)"
  mkdir -p "$(dirname "$LOG")"
  mvn -B quarkus:dev -Dquarkus.console.enabled=false > "$LOG" 2>&1 < /dev/null &
  APP=$!
  for _ in $(seq 120); do
    grep -q 'Listening on' "$LOG" && return
    kill -0 "$APP" 2>/dev/null || break
    sleep 1
  done
  echo "The test app did not start:"
  tail -20 "$LOG"
  exit 1
}

new_token() {
  curl -s -X POST "$BASE/test/connect?tenant=$1&user=$2"
}

# mcp <token or ""> <json> [more curl options]: prints the whole answer, headers included
mcp() {
  local token=$1 json=$2
  shift 2
  [ -n "$token" ] && set -- -H "Authorization: Bearer $token" "$@"
  curl -s -i "$BASE/mcp" -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' -d "$json" "$@" | tr -d '\r'
}

# check <what> <expected text> <answer>
check() {
  if [[ "$3" == *"$2"* ]]; then
    echo "  ok      $1"
  else
    echo "  FAILED  $1"
    echo "          expected: $2"
    echo "          got:      $(head -c 400 <<< "$3")"
    FAILED=1
  fi
}

INITIALIZE='{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"run-tests","version":"1"}}}'
INITIALIZED='{"jsonrpc":"2.0","method":"notifications/initialized"}'
WHOAMI='{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"whoami","arguments":{}}}'

if [ "${1:-}" = serve ]; then
  start_app
  TOKEN=$(new_token shop-a ann)
  cat <<TEXT

The test app runs on $BASE. To connect Claude Code as user "ann" of "shop-a" (the token lasts 10 minutes):

  claude mcp add --transport http mcp-trial $BASE/mcp --header "Authorization: Bearer $TOKEN"

Then ask it to use the whoami tool. Afterwards:

  claude mcp remove mcp-trial

Press Ctrl+C to stop the test app.
TEXT
  wait "$APP"
  exit
elif [ $# -gt 0 ]; then
  sed -n '2,5p' "$0"
  exit 1
fi

docker info > /dev/null 2>&1 || { echo "Docker is not running."; exit 1; }

echo "== Automatic tests"
MVN_LOG=$(mktemp)
# From the parent folder, so that the extension itself is built first.
if (cd .. && mvn -B install) > "$MVN_LOG" 2>&1; then
  grep -E 'Tests run:.*[0-9]$' "$MVN_LOG" | tail -1
  rm -f "$MVN_LOG"
else
  grep -E '^\[ERROR\]' "$MVN_LOG" | head -30
  echo "The automatic tests FAILED. Full output: $MVN_LOG"
  exit 1
fi

echo "== Calls to the running test app"
start_app
ANN=$(new_token shop-a ann)
BOB=$(new_token shop-b bob)

check "no token: login is asked for"         "401 Unauthorized"          "$(mcp "" "$INITIALIZE")"
check "wrong token: refused"                 "invalid_token"             "$(mcp nonsense "$INITIALIZE")"

ANSWER=$(mcp "$ANN" "$INITIALIZE")
check "good token: connected"                "200 OK"                    "$ANSWER"
SESSION=$(awk 'tolower($1) == "mcp-session-id:" {print $2}' <<< "$ANSWER")
mcp "$ANN" "$INITIALIZED" -H "Mcp-Session-Id: $SESSION" > /dev/null
check "a tool acts as ann inside shop-a"     "ann@shop-a [tenant]"       "$(mcp "$ANN" "$WHOAMI" -H "Mcp-Session-Id: $SESSION")"
check "the token does not open a web page"   "401 Unauthorized"          "$(curl -s -i "$BASE/web/me" -H "Authorization: Bearer $ANN")"

curl -s -X POST "$BASE/test/access?tenant=shop-a&on=false"
check "switched off: ann is blocked at once" "Agent access is turned off" "$(mcp "$ANN" "$WHOAMI" -H "Mcp-Session-Id: $SESSION")"
check "switched off: bob of shop-b is not"   "200 OK"                    "$(mcp "$BOB" "$INITIALIZE")"
curl -s -X POST "$BASE/test/access?tenant=shop-a&on=true"
check "switched on again: ann is back"       "ann@shop-a"                "$(mcp "$ANN" "$WHOAMI" -H "Mcp-Session-Id: $SESSION")"

echo
if [ "$FAILED" = 0 ]; then echo "Everything passed."; else echo "Some calls FAILED."; fi
exit "$FAILED"
