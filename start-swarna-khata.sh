#!/usr/bin/env bash
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
echo "Starting Swarna Khata Services..."

(cd "$DIR/customer-kyc-service" && mvn spring-boot:run) &
KYC_PID=$!

echo "Waiting for customer-kyc-service (:8081)..."
until curl -s http://localhost:8081/api/customers >/dev/null 2>&1; do
  sleep 2
done
echo "customer-kyc-service is UP!"

(cd "$DIR/gold-loan-service" && mvn spring-boot:run) &
LOAN_PID=$!

echo "Waiting for gold-loan-service (:8082)..."
until curl -s http://localhost:8082/ >/dev/null 2>&1; do
  sleep 2
done
echo "gold-loan-service is UP! Opening http://localhost:8082 ..."

if command -v open >/dev/null 2>&1; then
  open http://localhost:8082
elif command -v xdg-open >/dev/null 2>&1; then
  xdg-open http://localhost:8082
fi

trap "kill $KYC_PID $LOAN_PID 2>/dev/null || true" EXIT
wait
