#!/usr/bin/env bash
# Swarna Khata - starts BOTH servers with one command:   ./run-servers.sh
#   1) customer-kyc-service  (port 8081)  - login, customers, ID proofs
#   2) gold-loan-service     (port 8082)  - loans, search screen, the web page
# Press Ctrl+C to stop both. Logs: logs/customer-kyc.log and logs/gold-loan.log
set -u
DIR="$(cd "$(dirname "$0")" && pwd)"
# e-mail settings (optional): export everything in mail.env
[ -f "$DIR/mail.env" ] && { set -a; . "$DIR/mail.env"; set +a; }
LOGS="$DIR/logs"
mkdir -p "$LOGS"

need() { command -v "$1" >/dev/null 2>&1 || { echo "ERROR: '$1' is not installed or not on PATH. $2"; exit 1; }; }
need java "Install Java 17 or newer."
need mvn  "Install Apache Maven."
need curl "Install curl."

port_busy() { curl -s -o /dev/null --max-time 2 "http://localhost:$1/" 2>/dev/null; }
for p in 8081 8082; do
  if port_busy "$p"; then
    echo "ERROR: something is already running on port $p. Stop it first (an older copy of this app?)."
    exit 1
  fi
done

PIDS=()
cleanup() {
  echo; echo "Stopping servers..."
  for pid in "${PIDS[@]:-}"; do [ -n "$pid" ] && kill "$pid" 2>/dev/null; done
  # mvn spring-boot:run starts a child Java process; stop those too
  pkill -f "customer-kyc-service" 2>/dev/null
  pkill -f "gold-loan-service" 2>/dev/null
  exit 0
}
trap cleanup INT TERM EXIT

wait_for() {  # name port seconds log
  local name="$1" port="$2" limit="$3" log="$4" waited=0
  printf "Waiting for %s (port %s)" "$name" "$port"
  until port_busy "$port"; do
    if ! kill -0 "${PIDS[-1]}" 2>/dev/null; then
      echo; echo "ERROR: $name stopped. Last log lines:"; tail -n 25 "$log"
      echo "Check that PostgreSQL is running and the database exists (see init-db.sql: CREATE DATABASE gold_loan_db;)."
      exit 1
    fi
    if [ "$waited" -ge "$limit" ]; then
      echo; echo "ERROR: $name did not start within ${limit}s. See $log"; exit 1
    fi
    printf "."; sleep 2; waited=$((waited + 2))
  done
  echo " UP"
}

echo "Starting Swarna Khata..."
( cd "$DIR/customer-kyc-service" && exec mvn -q spring-boot:run ) >"$LOGS/customer-kyc.log" 2>&1 &
PIDS+=($!)
wait_for "customer-kyc-service" 8081 240 "$LOGS/customer-kyc.log"

( cd "$DIR/gold-loan-service" && exec mvn -q spring-boot:run ) >"$LOGS/gold-loan.log" 2>&1 &
PIDS+=($!)
wait_for "gold-loan-service" 8082 240 "$LOGS/gold-loan.log"

URL="http://localhost:8082"
echo
echo "Both servers are running. Open: $URL   (Ctrl+C here stops both)"
if command -v open >/dev/null 2>&1; then open "$URL"
elif command -v xdg-open >/dev/null 2>&1; then xdg-open "$URL" >/dev/null 2>&1
fi
wait
