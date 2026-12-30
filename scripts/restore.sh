#!/usr/bin/env bash
# 從備份檔還原資料庫。會以備份內容取代資料庫現有的全部資料，執行前請先停止應用程式。
#
#   scripts/restore.sh backup/gatepass_20261229_020000.dump
#
# 連線方式與 backup.sh 相同。還原後啟動應用程式，以系統管理員登入，
# 到「稽核日誌」按「驗證完整性」，確認還原的資料完整。
set -euo pipefail
cd "$(dirname "$0")/.."

FILE="${1:?請指定備份檔}"
[ -f "$FILE" ] || { echo "找不到備份檔：$FILE" >&2; exit 1; }

read -r -p "即將以 $FILE 取代資料庫現有資料，輸入 yes 繼續：" answer
[ "$answer" = "yes" ] || { echo "已取消"; exit 1; }

if [ -n "${PGHOST:-}" ]; then
    pg_restore --clean --if-exists --no-owner --no-privileges --single-transaction \
        --dbname="${PGDATABASE:-gatepass}" "$FILE"
else
    docker compose stop app
    docker compose exec -T db pg_restore -U gatepass --clean --if-exists --no-owner --no-privileges \
        --single-transaction --dbname=gatepass < "$FILE"
    docker compose start app
fi
echo "還原完成"
