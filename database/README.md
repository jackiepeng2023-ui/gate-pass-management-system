# 資料庫匯出

資料庫：PostgreSQL 16。兩個檔案都由 `pg_dump` 產生。

| 檔案 | 內容 |
|---|---|
| `schema.sql` | 只有結構：資料表、限制條件、索引、觸發程序（資料庫版本 V4） |
| `gatepass_demo.sql` | 結構＋示範資料：12 位人員、179 張放行單（含 4 張紙本補登與掃描檔）、735 筆稽核紀錄、430 則通知，期間 2026-11-16 至 2026-12-28 |

## 載入示範資料

```bash
psql -U postgres -c "CREATE ROLE gatepass LOGIN PASSWORD '自訂密碼'"
psql -U postgres -c "CREATE DATABASE gatepass OWNER gatepass ENCODING 'UTF8'"
psql -U gatepass -d gatepass -v ON_ERROR_STOP=1 -f gatepass_demo.sql
```

需要 psql 16.10 以上的版本。載入後啟動系統時使用：

```
DEMO_DATA=true
AUDIT_HMAC_KEY=demo-only-audit-hmac-key-0123456789abcdef0123456789
```

示範帳號的密碼是 `Gate2026pass`（帳號清單見專案根目錄 `README.md`）。使用上面的示範金鑰，「稽核日誌 → 驗證完整性」才會通過。

## 不載入也可以

系統第一次啟動時會自動建立資料表；`DEMO_DATA=true` 時另外建立示範組織與帳號（沒有歷史單據）。

## 說明

- 示範資料由 `scripts/generate-demo-data.sh` 產生：啟動完整系統，以可控制的時鐘讓各角色經由正式 API 操作六週，不是直接寫入資料表，所以單號連續、稽核雜湊鏈完整。
- 密碼欄位是 bcrypt 雜湊，不是明碼。
- 登入中的工作階段沒有匯出。
- 設計說明見 `docs/03-資料庫設計.md`。
