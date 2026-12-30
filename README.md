# 出廠放行單電子化系統（Gate Pass Management System）

> **去識別化說明**：本儲存庫為課程專案的公開版本。結案報告書與程式、文件中可辨識個人的資料（小組成員與客戶端姓名、文件作者資訊等）已移除或以「組員A」「組員B」「客戶端A」「客戶端B」等中性代號取代。系統畫面截圖與示範資料中的人名、公司名稱、電話皆為系統產生的示範資料，非真實個人資料。

去識別化的結案報告書：[docs/結案報告書_去識別化.docx](docs/結案報告書_去識別化.docx)

## 開發輔助工具與參考文檔

### 說明參考文檔

- [Odoo Gate Pass Management](https://apps.odoo.com/apps/modules/20.0/gate_pass_management)：具簽核流程、角色權限、附條碼的 A4 放行單 PDF，並可追蹤需歸還的物品與預計歸還日。
- [Guru107/gate_entry](https://github.com/Guru107/gate_entry)：管理物料進出廠，為 ERPNext 的附加模組。
- [Gatepasstracker（HARISHKUMAR023/gatepasstracker）](https://github.com/HARISHKUMAR023/gatepasstracker)：可申請、查進度，由管理者核准或退回。

### AI 輔助開發聲明

本系統的部分程式、測試與文件使用 AI 輔助開發工具 Claude 與 Antigravity 完成，作為補充使用；需求確認、審查與驗證工作由小組成員負責。

### 聲明

上述程式與模組僅作為參考，本專案僅供學術使用。

---

# 出廠放行單電子化作業系統

把紙本三聯式「出廠放行單」改成線上作業：經辦線上填單送審、主管線上簽核、警衛掃描條碼逐項查驗後放行，每一步都留下不可竄改的紀錄。出廠規定不變，放行單仍列印貼在貨品上。

本系統依《出廠放行單電子化作業 系統需求規格書 v1.0》的 12 項功能需求（FR-01 至 FR-12）與非功能需求實作，包含網頁前台、後台、後端服務與資料庫，並附自動化測試、部署檔與操作文件。

| 項目 | 內容 |
|---|---|
| 版本 | 1.0.0 |
| 前端 | React 19、TypeScript、Ant Design 6（Vite 建置） |
| 後端 | Java 21、Spring Boot 4.2（Spring Security、JDBC、Flyway、Spring Session） |
| 資料庫 | PostgreSQL 16 |
| 部署 | 單一可執行檔（前端已打包在內）＋ PostgreSQL；附 Docker Compose 與 HTTPS 反向代理設定 |

## 1. 功能總覽

| 身分 | 畫面 | 能做的事 |
|---|---|---|
| 經辦（所有員工） | 經辦工作台、新增放行單、我的草稿、歷史查詢 | 填單、存草稿與常用範本、送審取得單號與條碼、核准後列印 PDF、退回後修改重送、改派主管、撤回或作廢 |
| 一級／二級主管 | 主管簽核 | 只看到指定給自己的單；核准、退回（須寫原因）、查看簽核歷程 |
| 警衛 | 出廠查驗 | 條碼槍掃描或輸入單號；只有已核准、未出廠、未逾期的單可放行；逐項核對後確認出廠，或退回經辦 |
| 總務 | 統計、逾期彙整、授權管理、稽核日誌、歷史查詢（全部單位） | 每日單據統計、逾期失效清單與每週通知、指派警衛／總務／紙本補登授權、查稽核紀錄並驗證完整性 |
| 系統管理員 | 系統設定、員工目錄、登入紀錄 | 調整業務規則（有效天數、單號字首、單位清單……）、維護帳號（未接 ERP 時） |
| 取得授權者 | 紙本補登 | 系統異常期間的紙本放行單，補登實體單號、出廠日期與掃描檔，送主管審核後留存 |

畫面截圖見 [docs/07-使用者操作手冊.md](docs/07-使用者操作手冊.md)。

## 2. 啟動方式

### 2.1 不使用 Docker（本專案實際驗證的方式）

需要：JDK 21、Maven 3.9、Node.js 22、PostgreSQL 16。

```bash
# 1. 建立資料庫與帳號（以 PostgreSQL 管理者身分執行）
psql -U postgres -c "CREATE ROLE gatepass LOGIN PASSWORD '請改成自己的密碼'"
psql -U postgres -c "CREATE DATABASE gatepass OWNER gatepass ENCODING 'UTF8'"

# 2.（選用）載入示範資料庫：六週的歷史單據，登入後各角色都有待辦
psql -U gatepass -d gatepass -v ON_ERROR_STOP=1 -f database/gatepass_demo.sql

# 3. 建置：先前端、再後端（後端會把前端成品打包進同一個檔案）
cd frontend && npm ci && npm run build && cd ..
cd backend && mvn -DskipTests package && cd ..

# 4. 啟動
export DB_URL=jdbc:postgresql://localhost:5432/gatepass
export DB_USER=gatepass
export DB_PASSWORD='請改成自己的密碼'
export AUDIT_HMAC_KEY=demo-only-audit-hmac-key-0123456789abcdef0123456789   # 示範值，正式環境請更換
export DEMO_DATA=true
export DIRECTORY_INITIAL_PASSWORD=Gate2026pass
export COOKIE_SECURE=false        # 沒有 HTTPS 的本機測試才需要；正式環境不要設
java -jar backend/target/gatepass.jar
```

開啟 <http://localhost:8080>。資料表由系統在第一次啟動時自動建立（Flyway），不需要手動執行建表指令。

### 2.2 使用 Docker Compose（含 HTTPS）

```bash
cp .env.example .env          # 修改 DB_PASSWORD；正式環境另外更換 AUDIT_HMAC_KEY 並設 DEMO_DATA=false
docker compose up -d --build                                             # 空的資料庫
docker compose -f docker-compose.yml -f docker-compose.demo.yml up -d --build   # 或：連同示範資料庫
```

開啟 `https://localhost`（或 `.env` 裡的 `SITE_ADDRESS`）。

> Docker 相關檔案（Dockerfile、docker-compose.yml、Caddyfile）在撰寫環境中沒有 Docker 可以執行，**尚未實際建置與啟動過**；第一次使用請先在測試機驗證。其餘內容的驗證情形見第 6 節。

### 2.3 示範帳號

`DEMO_DATA=true` 時系統會建立示範組織。密碼都是 `DIRECTORY_INITIAL_PASSWORD` 設定的值（範例為 `Gate2026pass`）。

| 工號 | 姓名 | 單位 | 身分 |
|---|---|---|---|
| 1001 | 王小明 | 製造部 | 經辦；有紙本補登授權 |
| 1002 | 林雅婷 | 研發部 | 經辦 |
| 1003 | 張志豪 | 資材部 | 經辦 |
| 2001 | 陳大華 | 製造部 | 一級主管 |
| 2002 | 李建國 | 製造部 | 二級主管 |
| 2003／2004 | 黃淑芬／吳俊賢 | 研發部 | 一級／二級主管 |
| 2005 | 劉美玲 | 資材部 | 一級主管 |
| 3001／3002 | 張志明／許文雄 | 警衛室 | 警衛 |
| 4001 | 蔡宜君 | 總務部 | 總務兼系統管理員；有紙本補登授權 |
| 4002 | 周建宏 | 總務部 | 總務（一級主管） |

建議的體驗順序：1001 新增放行單 → 2002 核准 → 1001 列印 PDF → 3001 掃描或輸入單號、逐項核對、確認出廠 → 4001 看統計與稽核日誌。

正式環境請設 `DEMO_DATA=false`：不會建立示範帳號；系統會拒絕以示範用的稽核金鑰啟動。

## 3. 目錄結構

```
backend/     後端（Java）。src/main/resources/db/migration 是資料庫結構；src/test 是自動化測試
frontend/    前端（React + TypeScript）
database/    資料庫匯出：schema.sql（結構）、gatepass_demo.sql（結構＋示範資料）
e2e/         瀏覽器端對端測試（Playwright）
scripts/     備份、還原、產生示範資料、效能量測
docs/        文件（見下表）
Dockerfile、docker-compose.yml、Caddyfile、.env.example   部署檔
.github/workflows/ci.yml   持續整合：每次推送自動建置並執行全部測試
```

## 4. 文件

| 文件 | 內容 |
|---|---|
| [01-需求追溯矩陣](docs/01-需求追溯矩陣.md) | 12 項功能需求與非功能需求，各自對應的實作、畫面與測試 |
| [02-系統架構](docs/02-系統架構.md) | 元件、狀態轉移、併行與時間的處理方式、技術選型理由 |
| [03-資料庫設計](docs/03-資料庫設計.md) | 資料表、限制條件、索引、保存 |
| [04-API與ERP介接規格](docs/04-API與ERP介接規格.md) | 系統 API 一覽；ERP 需要提供的 Web API |
| [05-測試計畫與報告](docs/05-測試計畫與報告.md) | 測試範圍、方法、結果、效能數據、未涵蓋項目 |
| [06-部署與維運手冊](docs/06-部署與維運手冊.md) | 環境設定、HTTPS、備份還原、升級、監控、異常處理 |
| [07-使用者操作手冊](docs/07-使用者操作手冊.md) | 各身分的操作步驟與畫面 |
| [08-資安設計](docs/08-資安設計.md) | 威脅與對應的控制措施 |
| [09-待確認事項與預設規則](docs/09-待確認事項與預設規則.md) | 規格書列為「待確認」的事項，本系統採用的預設值與調整方式 |
| [10-驗收紀錄](docs/10-驗收紀錄.md) | 逐項驗收結果與簽核欄 |

## 5. 執行測試

```bash
# 後端整合測試（需要一個空的 PostgreSQL 資料庫，每次執行會清空重建）
cd backend
TEST_DB_URL=jdbc:postgresql://localhost:5432/gatepass_test TEST_DB_USER=gatepass TEST_DB_PASSWORD=... mvn test

# 瀏覽器端對端測試（系統需已啟動且 DEMO_DATA=true，建議使用空的資料庫）
cd e2e && pip install -r requirements.txt && playwright install chromium
E2E_BASE_URL=http://localhost:8080 E2E_PASSWORD=Gate2026pass python3 e2e.py screenshots

# 效能量測（先以 scripts/perf/seed.sql 建立 20 萬張歷史單據）
PERF_BASE_URL=http://localhost:8080 PERF_PASSWORD=Gate2026pass python3 scripts/perf/measure.py
```

## 6. 驗證情形

| 項目 | 結果 | 驗證方式 |
|---|---|---|
| 後端自動化測試 | 50 項全部通過 | 實際執行（真實 HTTP、工作階段、PostgreSQL 16） |
| 瀏覽器端對端測試 | 49 項檢查全部通過，瀏覽器主控台沒有錯誤或警告 | 實際執行（Chromium，五種身分完整流程，含手機寬度） |
| 效能 | 20 萬張放行單下，各項查詢中位數 5–139 毫秒；20 人同時查詢最慢 635 毫秒（目標 3 秒內） | 實際量測（2 核心測試機，資料庫與應用程式同機） |
| 條碼 | PDF 與畫面上的條碼皆可解碼為正確單號（Code 128） | 以條碼解碼程式驗證；**未以實體條碼槍與印表機驗證** |
| 資料庫匯出與還原 | `gatepass_demo.sql` 可載入空資料庫並通過稽核完整性驗證；備份、還原指令可用 | 實際執行（直接連線模式） |
| Docker 映像檔與 Compose、HTTPS 反向代理 | **未驗證** | 撰寫環境沒有 Docker |
| 介接真實的企業 ERP | **未驗證**；已用相同規格的內建模擬器走完整介接路徑 | ERP 的 API 規格仍待確認（見 docs/09） |
| 實際寄信 | 以測試用 SMTP 伺服器驗證寄送內容與流程；**未連接企業郵件伺服器** | 郵件伺服器待確認 |
| GitHub Actions | **未驗證** | 設定檔未在 GitHub 上執行過 |

## 7. 授權與第三方元件

放行單 PDF 內嵌 Noto Sans TC 字型（SIL Open Font License 1.1，授權文字在 `backend/src/main/resources/fonts/OFL.txt`）。其餘相依套件見 `backend/pom.xml` 與 `frontend/package.json`。
