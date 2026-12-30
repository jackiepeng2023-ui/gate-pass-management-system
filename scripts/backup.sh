#!/usr/bin/env bash
# 備份資料庫（含放行單、簽核與稽核紀錄、紙本補登附件），並刪除超過保存天數的舊備份。
#
#   scripts/backup.sh [備份目錄=./backup] [保存天數=35]
#
# 連線方式（擇一）：
#   1. 單機 Docker 部署：在專案目錄執行，會經由 docker compose 的 db 容器備份。
#   2. 其他部署：設定 PGHOST、PGPORT、PGUSER、PGPASSWORD、PGDATABASE 後執行（需安裝 pg_dump 16）。
#
# 建議每天排程一次，並把備份目錄同步到另一台主機或雲端儲存空間。
set -euo pipefail
cd "$(dirname "$0")/.."

DIR="${1:-./backup}"
KEEP_DAYS="${2:-35}"
mkdir -p "$DIR"
FILE="$DIR/gatepass_$(date +%Y%m%d_%H%M%S).dump"

if [ -n "${PGHOST:-}" ]; then
    pg_dump --format=custom --no-owner --no-privileges --file="$FILE" "${PGDATABASE:-gatepass}"
else
    docker compose exec -T db pg_dump -U gatepass --format=custom --no-owner --no-privileges gatepass > "$FILE"
fi

# 確認備份檔可以讀取（列出內容），讀不出來就當作失敗
if [ -n "${PGHOST:-}" ]; then
    pg_restore --list "$FILE" > /dev/null
else
    docker compose exec -T db pg_restore --list < "$FILE" > /dev/null
fi

find "$DIR" -name 'gatepass_*.dump' -type f -mtime +"$KEEP_DAYS" -delete
echo "備份完成：$FILE（$(du -h "$FILE" | cut -f1)）"
