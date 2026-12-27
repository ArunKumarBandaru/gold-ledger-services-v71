#!/bin/bash
# ADDS the data from a backup (swarna-data-backup.tar.gz) to the data already in /data.
# Runs inside a temporary container. Nothing existing is deleted or changed.
set -eo pipefail
PGBIN=${PGBIN:-/usr/lib/postgresql/16/bin}
CUR=${CUR:-/data}                  # live data
INC=${INC:-/incoming}              # where the backup is unpacked
IN=${IN:-/in}                      # folder holding the backup file
SQL=${SQL:-/merge/merge.sql}
PGUSER_OS=${PGUSER_OS:-postgres}
P1=${P1:-5432}; P2=${P2:-5433}
BK="$IN/${BACKUP_FILE:-swarna-data-backup.tar.gz}"

[ -f "$BK" ] || { echo "$(basename "$BK") not found."; exit 2; }
[ -s "$CUR/pgdata/PG_VERSION" ] || { echo "This computer has no data yet. Start the app once first, or use 'restore' instead."; exit 2; }

mkdir -p "$INC"
tar xzpf "$BK" -C "$INC"
[ -s "$INC/pgdata/PG_VERSION" ] || { echo "The backup file does not contain a database."; exit 2; }
chown -R "$PGUSER_OS":"$PGUSER_OS" "$INC/pgdata"; chmod 700 "$INC/pgdata"

stop_all() {
  su "$PGUSER_OS" -c "$PGBIN/pg_ctl -D $INC/pgdata -m fast -w stop" >/dev/null 2>&1 || true
  su "$PGUSER_OS" -c "$PGBIN/pg_ctl -D $CUR/pgdata -m fast -w stop" >/dev/null 2>&1 || true
}
trap stop_all EXIT

su "$PGUSER_OS" -c "$PGBIN/pg_ctl -D $CUR/pgdata -o '-c listen_addresses=127.0.0.1 -c port=$P1 -c unix_socket_directories=/tmp' -w -l /tmp/cur.log start" >/dev/null
su "$PGUSER_OS" -c "$PGBIN/pg_ctl -D $INC/pgdata -o '-c listen_addresses=127.0.0.1 -c port=$P2 -c unix_socket_directories=/tmp' -w -l /tmp/inc.log start" >/dev/null

q() { "$PGBIN/psql" -h 127.0.0.1 -p "$1" -U postgres -d gold_loan_db -v ON_ERROR_STOP=1 -tAc "$2"; }

# Both sides must have the same database version (same app version on both computers).
V1=$(q $P1 "SELECT count(*) FROM swarna_khata.flyway_schema_history WHERE success")
V2=$(q $P2 "SELECT count(*) FROM swarna_khata.flyway_schema_history WHERE success")
if [ "$V1" != "$V2" ]; then
  echo "The two computers run different app versions (database version $V1 here, $V2 in the backup)."
  echo "Build/load the same swarna-khata-all.tar on both, start the app once, then try again."
  exit 3
fi

# Safety copy of the current data, saved next to the backup file.
SAFE="$IN/before-merge-$(date +%Y%m%d-%H%M%S).sql"
"$PGBIN/pg_dump" -h 127.0.0.1 -p $P1 -U postgres gold_loan_db > "$SAFE"
echo "Safety copy of the current data saved as $(basename "$SAFE")"

# Copy the other computer's rows into a temporary schema, then merge them in one transaction.
q $P1 "DROP SCHEMA IF EXISTS incoming CASCADE; CREATE SCHEMA incoming;
 CREATE TABLE incoming.customers (LIKE swarna_khata.customers);
 CREATE TABLE incoming.gold_loans (LIKE swarna_khata.gold_loans);
 CREATE TABLE incoming.partial_payments (LIKE swarna_khata.partial_payments);
 CREATE TABLE incoming.audit_logs (LIKE swarna_khata.audit_logs);
 CREATE TABLE incoming.app_users (LIKE swarna_khata.app_users);" >/dev/null
for t in customers gold_loans partial_payments audit_logs app_users; do
  "$PGBIN/psql" -h 127.0.0.1 -p $P2 -U postgres -d gold_loan_db -v ON_ERROR_STOP=1 -c "\copy swarna_khata.$t to stdout" \
   | "$PGBIN/psql" -h 127.0.0.1 -p $P1 -U postgres -d gold_loan_db -v ON_ERROR_STOP=1 -c "\copy incoming.$t from stdin"
done

"$PGBIN/psql" -h 127.0.0.1 -p $P1 -U postgres -d gold_loan_db -v ON_ERROR_STOP=1 -1 -tA -f "$SQL"
q $P1 "DROP SCHEMA incoming CASCADE" >/dev/null

# Photos: copy only files that are not here yet.
for d in id_proofs gold_images; do
  [ -d "$INC/$d" ] || continue
  mkdir -p "$CUR/$d"
  n=0
  while IFS= read -r -d '' f; do
    if [ ! -e "$CUR/$d/$f" ]; then mkdir -p "$(dirname "$CUR/$d/$f")"; cp "$INC/$d/$f" "$CUR/$d/$f"; n=$((n+1)); fi
  done < <(cd "$INC/$d" && find . -type f -print0)
  echo "Photos added in $d: $n"
done
echo "MERGE DONE"
