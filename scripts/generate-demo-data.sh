#!/usr/bin/env bash
# 產生示範資料庫並匯出。
#
# 做法：啟動完整的應用程式，用可控制的時鐘讓示範組織照實際流程操作約六週（經辦送審、主管簽核、
# 警衛查驗、逾期失效、每週彙整、紙本補登……），全部經由正式 API 產生，稽核雜湊鏈可通過驗證。
#
# 需要：JDK 21、Maven、可連線的 PostgreSQL 16（會清空並重建指定的資料庫）、pg_dump。
#
#   scripts/generate-demo-data.sh [結束時間] [開始時間]
#     結束時間  預設為現在，例如 2026-12-28T09:30:00Z
#     開始時間  預設為結束時間往前 43 天的台北時間上午 7 點
#
# 環境變數（括號內為預設值）：
#   DEMO_DB_URL (jdbc:postgresql://127.0.0.1:5432/gatepass_demo)、DEMO_DB_USER (gatepass)、DEMO_DB_PASSWORD
#   DEMO_PASSWORD (Gate2026pass)   示範帳號的初始密碼
#   DEMO_AUDIT_KEY                 示範資料的稽核金鑰，必須與載入後系統設定的 AUDIT_HMAC_KEY 相同
set -euo pipefail
cd "$(dirname "$0")/.."

END="${1:-$(date -u +%Y-%m-%dT%H:%M:00Z)}"
START="${2:-$(date -u -d "${END} -43 days" +%Y-%m-%dT23:00:00Z)}"
DB_URL="${DEMO_DB_URL:-jdbc:postgresql://127.0.0.1:5432/gatepass_demo}"
DB_USER="${DEMO_DB_USER:-gatepass}"
: "${DEMO_DB_PASSWORD:?請設定 DEMO_DB_PASSWORD}"
KEY="${DEMO_AUDIT_KEY:-demo-only-audit-hmac-key-0123456789abcdef0123456789}"

echo "示範資料期間：${START} 到 ${END}"
( cd backend && DEMO_GENERATE=true TEST_CLOCK_START="$START" DEMO_END="$END" \
    TEST_DB_URL="$DB_URL" TEST_DB_USER="$DB_USER" TEST_DB_PASSWORD="$DEMO_DB_PASSWORD" \
    APP_AUDIT_HMAC_KEY="$KEY" APP_DIRECTORY_INITIAL_PASSWORD="${DEMO_PASSWORD:-Gate2026pass}" \
    APP_MAIL_FROM="gatepass@example.com" APP_MAIL_BASE_URL="https://gatepass.example.com" \
    mvn -B -q test -Dtest=DemoDataGenerator -Dsurefire.failIfNoSpecifiedTests=false )

# 由 JDBC 網址取出主機、連接埠與資料庫名稱，交給 pg_dump
hostport="${DB_URL#jdbc:postgresql://}"; dbname="${hostport#*/}"; hostport="${hostport%%/*}"
host="${hostport%%:*}"; port="${hostport##*:}"; [ "$port" = "$host" ] && port=5432
export PGPASSWORD="$DEMO_DB_PASSWORD"
mkdir -p database
# 完整匯出（結構＋資料）。登入中的工作階段不匯出。
pg_dump -h "$host" -p "$port" -U "$DB_USER" -d "${dbname%%\?*}" --no-owner --no-privileges \
    --exclude-table-data='spring_session*' -f database/gatepass_demo.sql
# 只有結構
pg_dump -h "$host" -p "$port" -U "$DB_USER" -d "${dbname%%\?*}" --no-owner --no-privileges --schema-only \
    -f database/schema.sql
echo "已匯出 database/gatepass_demo.sql 與 database/schema.sql"
