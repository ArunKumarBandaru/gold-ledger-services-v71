#!/bin/bash
set -e
PGBIN=/usr/lib/postgresql/16/bin
PGDATA=/data/pgdata
mkdir -p /data/id_proofs /data/gold_images /data/caddy "$PGDATA"
chown postgres:postgres "$PGDATA"
chmod 700 "$PGDATA"

if [ ! -s "$PGDATA/PG_VERSION" ]; then
  echo "First start: creating the database..."
  su postgres -c "$PGBIN/initdb -D $PGDATA -U postgres --auth=trust -E UTF8"
fi

# make sure the app database exists, then hand over to supervisord
su postgres -c "$PGBIN/pg_ctl -D $PGDATA -o '-c listen_addresses=127.0.0.1' -w start"
su postgres -c "$PGBIN/psql -h 127.0.0.1 -U postgres -tAc \"SELECT 1 FROM pg_database WHERE datname='gold_loan_db'\"" | grep -q 1 \
  || su postgres -c "$PGBIN/createdb -h 127.0.0.1 -U postgres gold_loan_db"
su postgres -c "$PGBIN/pg_ctl -D $PGDATA -m fast -w stop"

echo "Starting Swarna Khata..."
exec /usr/bin/supervisord -c /etc/supervisor/supervisord.conf
