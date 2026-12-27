#!/usr/bin/env bash
# Daily-style backup: database + uploaded ID proof/Gold photos into ./backups/
set -e
cd "$(dirname "$0")/.."
mkdir -p backups
STAMP=$(date +%Y%m%d-%H%M)
docker compose exec -T db pg_dump -U postgres gold_loan_db | gzip > "backups/db-$STAMP.sql.gz"
docker run --rm -v "$(basename "$PWD")_id_proofs:/a:ro" -v "$(basename "$PWD")_gold_images:/b:ro" -v "$PWD/backups:/out" alpine \
  tar czf "/out/files-$STAMP.tar.gz" -C / a b
echo "Saved backups/db-$STAMP.sql.gz and backups/files-$STAMP.tar.gz - copy them off the server too."
