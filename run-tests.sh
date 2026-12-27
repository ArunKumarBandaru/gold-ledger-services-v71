#!/usr/bin/env bash
# Runs the automated tests for both services against throw-away PostgreSQL test databases (names end with _test).
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
export PGPASSWORD="${PGPASSWORD:-123}"
export TEST_DB_USER="${TEST_DB_USER:-postgres}" TEST_DB_PASSWORD="$PGPASSWORD"
if command -v psql >/dev/null; then
  for db in kyc_test gold_loan_test; do psql -U "$TEST_DB_USER" -h localhost -tc "CREATE DATABASE $db" 2>/dev/null || true; done
fi
( cd "$DIR/customer-kyc-service" && mvn -B test )
( cd "$DIR/gold-loan-service" && mvn -B test )
echo "ALL TESTS PASSED"
