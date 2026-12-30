# API 與 ERP 介接規格

## 1. 共通規則

| 項目 | 規則 |
|---|---|
| 位置 | 所有 API 在 `/api` 之下，回傳 JSON（PDF、條碼、附件、CSV 除外） |
| 登入狀態 | 以工作階段 Cookie（`GATEPASS_SESSION`，HttpOnly）識別；未登入一律回 401 |
| 防跨站請求偽造 | 寫入請求（POST、PUT、DELETE）必須在標頭 `X-XSRF-TOKEN` 帶上 Cookie `XSRF-TOKEN` 的值，否則回 403 |
| 時間格式 | ISO 8601、UTC，例如 `2026-12-29T02:11:26Z`；日期為 `2026-12-29` |
| 分頁 | `page`（從 1 開始）、`size`（最多 100）；回傳 `{items, total, page, size}` |
| 併行控制 | 異動放行單時帶上畫面取得的 `version`；與資料庫不一致時回 409 |

錯誤回應格式：

```json
{
  "status": 422,
  "code": "VALIDATION",
  "message": "請填寫攜出對象名稱",
  "fields": { "recipientName": "請填寫攜出對象名稱", "items[0].unit": "請選擇單位" },
  "traceId": "..."
}
```

| 狀態碼 | 意義 |
|---|---|
| 400 | 參數不正確 |
| 401 | 未登入，或帳號密碼錯誤（`INVALID_CREDENTIALS`） |
| 403 | 沒有權限；缺少防偽造權杖；帳號已停用 |
| 404 | 資料不存在，或不在可查看的範圍內（兩者回應相同） |
| 409 | 目前狀態不允許這個動作；版本不一致；重複放行 |
| 422 | 欄位檢核未通過（`fields` 逐欄說明） |
| 423 | 帳號鎖定中（`ACCOUNT_LOCKED`） |
| 429 | 同一來源的登入嘗試過多 |
| 503 | 帳號驗證服務（ERP）無法連線 |

## 2. API 一覽

「身分」欄：登入＝任何已登入的員工；其餘為需要的角色。資料範圍另外依身分限制（見 [02-系統架構](02-系統架構.md) 第 7 節）。

### 2.1 登入與共用資料

| 方法 | 路徑 | 身分 | 說明 |
|---|---|---|---|
| GET | `/api/meta/public` | 不需登入 | 登入頁用：系統名稱、公司名稱、鎖定規則 |
| GET | `/api/auth/session` | 不需登入 | 目前的登入狀態與使用者資料、角色 |
| POST | `/api/auth/login` | 不需登入 | `{employeeNo, password}`；成功後換發新的工作階段 |
| POST | `/api/auth/logout` | 登入 | 登出 |
| POST | `/api/auth/change-password` | 登入 | 變更自己的密碼（只在使用內建員工目錄時可用） |
| GET | `/api/meta` | 登入 | 選項與規則：狀態、對象類別、單位清單、事由選項、有效天數等 |
| GET | `/api/approvers?deptCode=` | 登入 | 可指定的核准主管（本單位的一級、二級主管） |
| GET | `/api/departments` | 登入 | 單位清單（一般員工只有自己的單位） |

### 2.2 草稿（FR-01）

| 方法 | 路徑 | 說明 |
|---|---|---|
| GET | `/api/drafts` | 我的草稿與常用範本 |
| GET | `/api/drafts/{id}` | 一份草稿 |
| POST | `/api/drafts` | 新增：`{title, template, payload}` |
| PUT | `/api/drafts/{id}` | 修改 |
| DELETE | `/api/drafts/{id}` | 刪除 |

### 2.3 放行單（FR-02、03、06、07、11）

| 方法 | 路徑 | 身分 | 說明 |
|---|---|---|---|
| GET | `/api/dashboard` | 登入 | 經辦工作台：各狀態張數、最新單據、待簽核與待出廠數 |
| GET | `/api/permits` | 登入 | 查詢。`scope`＝`mine`（預設）、`dept`、`approver`（主管）、`all`（總務）；`status`（可多個，逗號分隔）、`source`、`dateField`（`APPLY`、`EXPECTED`、`EXIT`、`EXPIRE`）、`from`、`to`、`keyword`、`permitNo`、`page`、`size` |
| GET | `/api/permits/export` | 登入 | 同上條件，匯出 CSV（一次最多 20,000 筆，超過時要求縮小範圍，不會只匯出一部分） |
| POST | `/api/permits` | 登入 | 送出申請（取號）。內容見下方範例；可帶 `draftId` 表示由草稿送出 |
| GET | `/api/permits/{id}` | 登入 | 明細：單據、可執行的動作、簽核歷程、附件 |
| PUT | `/api/permits/{id}` | 申請人 | 退回或失效後修改原單重送 |
| POST | `/api/permits/{id}/reassign` | 申請人 | 改派核准主管：`{approverEmpNo, version}` |
| POST | `/api/permits/{id}/cancel` | 申請人 | 撤回或作廢：`{reason, version}` |
| POST | `/api/permits/{id}/approve` | 被指定的主管 | 核准：`{version}` |
| POST | `/api/permits/{id}/return` | 被指定的主管 | 退回：`{reason, version}` |
| GET | `/api/permits/{id}/pdf` | 看得到該單的人 | 放行單 PDF（已核准或已出廠才可輸出）；`download=true` 為下載 |
| GET | `/api/permits/{id}/barcode.svg` | 看得到該單的人 | 畫面用的條碼 |
| GET | `/api/attachments/{id}` | 看得到該單的人 | 紙本補登附件 |

送出申請的內容：

```json
{
  "expectedExitDate": "2026-12-29",
  "recipientType": "CUSTOMER",
  "recipientName": "瑞昇電子股份有限公司",
  "recipientPhone": "04-2359-1188",
  "purpose": "出貨",
  "remark": "隨貨附出貨單與檢驗報告",
  "approverEmpNo": "2002",
  "items": [
    { "name": "線束成品", "spec": "WH-2208 主線束", "quantity": 8, "unit": "箱", "remark": "" }
  ]
}
```

### 2.4 警衛查驗（FR-04、05、06）

| 方法 | 路徑 | 身分 | 說明 |
|---|---|---|---|
| GET | `/api/gate/lookup?no=` | 警衛 | 以系統單號或紙本單號查詢。回傳 `found`、`viewable`、`canExit`、狀態、提示文字；只有已核准或已出廠的單會附上內容 |
| GET | `/api/gate/overview` | 警衛 | 待出廠清單、近期查驗紀錄 |
| POST | `/api/gate/{id}/exit` | 警衛 | 確認出廠：`{version, method, checkedLines}`；`checkedLines` 必須包含全部項次 |
| POST | `/api/gate/{id}/return` | 警衛 | 貨品不符退回：`{reason, version, method}` |

### 2.5 紙本補登（FR-10）

| 方法 | 路徑 | 身分 | 說明 |
|---|---|---|---|
| GET | `/api/paper` | 有補登授權者、總務 | 補登紀錄：補登人看自己補登的，總務看全部 |
| POST | `/api/paper` | 有補登授權者 | `multipart/form-data`：`data`（JSON：紙本單號、出廠日期、單位、對象、貨品、審核主管）、`files`（1 到 5 個 PDF／JPG／PNG，單檔 10 MB 以內） |
| PUT | `/api/paper/{id}` | 補登人 | 退回後修改重送；不附檔案表示沿用原附件 |

主管審核使用 2.3 的核准、退回 API；審核通過後狀態直接成為已出廠。

### 2.6 管理（總務、系統管理員）

| 方法 | 路徑 | 身分 | 說明 |
|---|---|---|---|
| GET | `/api/admin/stats?from=&to=` | 總務 | 統計卡片、每日統計、各單位統計（期間最長 186 天） |
| GET | `/api/admin/overdue?from=&to=` | 總務 | 逾期失效清單 |
| POST | `/api/admin/overdue/digest` | 總務 | 立即彙整並寄送逾期通知 |
| GET | `/api/admin/notifications` | 總務 | 通知紀錄 |
| POST | `/api/admin/notifications/{id}/retry` | 總務 | 重新寄送失敗或未寄出的通知 |
| GET | `/api/admin/audit` | 總務 | 稽核日誌查詢：`permitNo`、`actor`、`action`、`from`、`to` |
| GET | `/api/admin/audit/verify` | 總務 | 驗證稽核日誌完整性 |
| GET | `/api/admin/users` | 總務 | 人員與授權 |
| PUT | `/api/admin/users/{empNo}/access` | 總務 | 設定角色與紙本補登授權：`{roles, canPaperBackfill}`；系統管理員角色只有系統管理員可以指派 |
| POST | `/api/admin/users/sync` | 總務 | 立即與帳號來源同步 |
| POST | `/api/admin/users/{empNo}/unlock` | 總務 | 解除登入鎖定 |
| GET | `/api/admin/system` | 總務 | 系統環境資訊 |
| GET、PUT | `/api/admin/settings` | 總務可看；系統管理員可改 | 業務規則 |
| GET | `/api/admin/login-events` | 系統管理員 | 最近 200 次登入嘗試 |
| GET、POST | `/api/admin/directory/departments` | 系統管理員 | 內建員工目錄：單位 |
| POST、PUT | `/api/admin/directory/employees[/{empNo}]` | 系統管理員 | 內建員工目錄：新增、修改、停用人員 |
| POST | `/api/admin/directory/employees/{empNo}/reset-password` | 系統管理員 | 重設密碼（產生一次性顯示的初始密碼） |

員工目錄維護只在「帳號來源為內建目錄」時可用；接上企業 ERP 後，人員與單位在 ERP 維護。

### 2.7 系統狀態

| 方法 | 路徑 | 說明 |
|---|---|---|
| GET | `/actuator/health`、`/actuator/health/readiness`、`/actuator/health/liveness` | 健康檢查（不需登入，不含內部細節） |

## 3. ERP 介接規格（FR-12）

本系統不保存員工密碼。登入時，把使用者輸入的帳號密碼以 HTTPS 交給 ERP 驗證；人員、單位、主管層級由 ERP 同步；登入錯誤的鎖定由 ERP 執行，因此對所有使用 ERP 帳號的系統一致生效。

規格書把 ERP 的 API 規格列為待確認。以下是本系統目前採用的介面：**ERP 端提供相同的四個端點即可直接介接**；若 ERP 的既有 API 格式不同，在後端新增一個 `ErpClient` 實作做轉換即可，其他程式不必修改。

設定：`ERP_MODE=http`、`ERP_BASE_URL=https://erp.example.com/api/v1`、`ERP_API_KEY=...`。每個請求都帶標頭 `X-API-Key`。

### 3.1 驗證帳號密碼

`POST {ERP_BASE_URL}/auth/verify`

```json
{ "employeeNo": "1001", "password": "使用者輸入的密碼" }
```

| HTTP 狀態 | `result` | 意義 | 其他欄位 |
|---|---|---|---|
| 200 | `OK` | 驗證成功 | `employee`：員工資料（格式見 3.3） |
| 401 | `INVALID_CREDENTIALS` | 帳號或密碼錯誤 | `remainingAttempts`：再錯幾次會鎖定（可省略） |
| 423 | `LOCKED` | 帳號鎖定中 | `lockedUntil`：鎖定到什麼時候 |
| 403 | `DISABLED` | 帳號已停用 | |
| 401，且沒有 `result` | — | API 金鑰不正確（視為服務異常，不會當成密碼錯誤） | |

回應範例：

```json
{ "result": "LOCKED", "employee": null, "lockedUntil": "2026-12-29T09:35:00Z", "remainingAttempts": null }
```

要求：

1. 帳號不存在與密碼錯誤的回應必須相同，避免被用來探測工號。
2. 錯誤次數與鎖定由 ERP 計算；規格為「錯誤超過三次鎖定四小時」，即第四次錯誤時鎖定。
3. ERP 無法連線或逾時（連線 3 秒、讀取 8 秒）時，本系統回報「帳號驗證服務暫時無法連線」，不會讓任何人登入，並提示改用紙本流程。

### 3.2 單位清單

`GET {ERP_BASE_URL}/departments`

```json
{ "items": [ { "code": "D200", "name": "製造部", "active": true } ] }
```

### 3.3 員工清單

`GET {ERP_BASE_URL}/employees`

```json
{
  "items": [
    {
      "employeeNo": "2002", "name": "李建國", "email": "2002@example.com",
      "deptCode": "D200", "deptName": "製造部", "title": "生產課課長",
      "managerLevel": 2, "active": true, "lockedUntil": null
    }
  ]
}
```

| 欄位 | 說明 |
|---|---|
| `managerLevel` | 0 一般員工、1 一級主管、2 二級主管。決定誰可以被指定為核准人 |
| `active` | false 表示離職或停用：本系統立即拒絕其登入與所有請求，歷史單據保留 |
| `email` | 通知信的收件地址；沒有就不寄，並在通知紀錄標示 |

同步時機：第一次啟動時、每天 02:00、每次登入（只更新登入者本人）、總務按「立即同步」。清單中沒有出現的人員會被停用。

### 3.4 解除鎖定（選用）

`POST {ERP_BASE_URL}/employees/{employeeNo}/unlock`，成功回 204。ERP 不提供時，本系統的「解除鎖定」按鈕會提示改由 ERP 管理者處理。

### 3.5 介接測試用的模擬器

設定 `ERP_SIMULATOR_API=true` 與 `ERP_SIMULATOR_API_KEY` 後，本系統會把內建員工目錄以上述規格開放在 `/erp-sim/api/v1`。把 `ERP_MODE` 設為 `http`、`ERP_BASE_URL` 指向它，就能在沒有真實 ERP 的情況下走完整的介接路徑（自動化測試 `erpWebApiContract` 即如此進行）。正式環境請保持關閉。
