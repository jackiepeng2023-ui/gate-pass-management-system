#!/usr/bin/env python3
"""
效能量測：對執行中的系統送出各種查詢與異動，量測回應時間。

  pip install requests
  PERF_BASE_URL=http://127.0.0.1:8080 PERF_PASSWORD=<示範帳號密碼> python3 measure.py [每項次數=30] [並行人數=20]

量測的是伺服器回應時間（含資料庫），不含瀏覽器繪製。需求規格書的目標：一般查詢 3 秒內回應。
"""
import os
import statistics
import sys
import threading
import time
from datetime import datetime, timedelta, timezone

import requests

BASE = os.environ.get("PERF_BASE_URL", "http://127.0.0.1:8080").rstrip("/")
PASSWORD = os.environ["PERF_PASSWORD"]
N = int(sys.argv[1]) if len(sys.argv) > 1 else 30
USERS = int(sys.argv[2]) if len(sys.argv) > 2 else 20
TAIPEI = timezone(timedelta(hours=8))


def login(emp: str) -> requests.Session:
    s = requests.Session()
    s.trust_env = False
    s.get(BASE + "/api/auth/session")
    r = s.post(BASE + "/api/auth/login", json={"employeeNo": emp, "password": PASSWORD},
               headers={"X-XSRF-TOKEN": s.cookies.get("XSRF-TOKEN")})
    r.raise_for_status()
    return s


def csrf(s: requests.Session) -> dict:
    return {"X-XSRF-TOKEN": s.cookies.get("XSRF-TOKEN")}


def timed(fn, n=N):
    times = []
    for _ in range(n):
        t = time.perf_counter()
        r = fn()
        times.append((time.perf_counter() - t) * 1000)
        if r.status_code >= 400:
            raise RuntimeError(f"{r.status_code} {r.text[:200]}")
    times.sort()
    return statistics.median(times), times[min(len(times) - 1, int(len(times) * 0.95))], times[-1]


def main() -> int:
    applicant, manager, guard, ga = login("1001"), login("2002"), login("3001"), login("4001")
    today = datetime.now(TAIPEI).date()
    month_ago = (today - timedelta(days=30)).isoformat()

    sample = ga.get(BASE + "/api/permits", params={"scope": "all", "page": 3, "size": 20}).json()
    total = sample["total"]
    some = sample["items"][5]
    old = ga.get(BASE + "/api/permits", params={"scope": "all", "status": "EXITED", "page": 2000, "size": 20}).json()["items"][0]
    print(f"資料量：放行單 {total:,} 張；每項量測 {N} 次；時間單位為毫秒\n")

    def new_permit():
        body = {"expectedExitDate": today.isoformat(), "recipientType": "CUSTOMER", "recipientName": "效能測試客戶",
                "recipientPhone": "", "purpose": "出貨", "remark": "", "approverEmpNo": "2002",
                "items": [{"name": "線束成品", "spec": "WH-PERF", "quantity": 3, "unit": "箱", "remark": ""},
                          {"name": "沖壓端子", "spec": "T-PERF", "quantity": 2, "unit": "箱", "remark": ""}]}
        return applicant.post(BASE + "/api/permits", json=body, headers=csrf(applicant))

    cases = [
        ("經辦工作台（個人統計＋最新單據）", lambda: applicant.get(BASE + "/api/dashboard")),
        ("歷史查詢：我送出的，第 1 頁", lambda: applicant.get(BASE + "/api/permits", params={"scope": "mine"})),
        ("歷史查詢：本單位（主管），第 1 頁", lambda: manager.get(BASE + "/api/permits", params={"scope": "dept"})),
        ("歷史查詢：全部單位（總務），第 1 頁", lambda: ga.get(BASE + "/api/permits", params={"scope": "all"})),
        ("歷史查詢：全部單位，第 5,000 頁", lambda: ga.get(BASE + "/api/permits", params={"scope": "all", "page": 5000})),
        ("歷史查詢：關鍵字「瑞昇」", lambda: ga.get(BASE + "/api/permits", params={"scope": "all", "keyword": "瑞昇"})),
        ("歷史查詢：關鍵字「wh-512」", lambda: ga.get(BASE + "/api/permits", params={"scope": "all", "keyword": "wh-512"})),
        ("歷史查詢：單號片段", lambda: ga.get(BASE + "/api/permits", params={"scope": "all", "permitNo": old["permitNo"][2:12]})),
        ("歷史查詢：狀態＝退回＋近 30 天", lambda: ga.get(BASE + "/api/permits", params={
            "scope": "all", "status": "RETURNED", "dateField": "APPLY", "from": month_ago, "to": today.isoformat()})),
        ("歷史查詢：出廠日期區間（近 30 天）", lambda: ga.get(BASE + "/api/permits", params={
            "scope": "all", "dateField": "EXIT", "from": month_ago, "to": today.isoformat()})),
        ("放行單明細（含貨品與簽核歷程）", lambda: ga.get(BASE + f"/api/permits/{some['id']}")),
        ("主管待簽核清單", lambda: manager.get(BASE + "/api/permits", params={"scope": "approver", "status": "PENDING"})),
        ("警衛掃碼查詢", lambda: guard.get(BASE + "/api/gate/lookup", params={"no": old["permitNo"]})),
        ("警衛待出廠清單與近期查驗", lambda: guard.get(BASE + "/api/gate/overview")),
        ("總務統計（近 30 天＋未來 7 天）", lambda: ga.get(BASE + "/api/admin/stats", params={
            "from": month_ago, "to": (today + timedelta(days=7)).isoformat()})),
        ("逾期失效清單（近 30 天）", lambda: ga.get(BASE + "/api/admin/overdue", params={"from": month_ago, "to": today.isoformat()})),
        ("稽核日誌第 1 頁", lambda: ga.get(BASE + "/api/admin/audit")),
        ("稽核日誌：依單號", lambda: ga.get(BASE + "/api/admin/audit", params={"permitNo": old["permitNo"]})),
        ("送出申請（寫入＋取號＋稽核）", new_permit),
    ]
    print(f"{'項目':<34}{'中位數':>8}{'95%':>8}{'最大':>8}")
    worst = 0.0
    for name, fn in cases:
        med, p95, mx = timed(fn)
        worst = max(worst, mx)
        print(f"{name:<34}{med:>8.0f}{p95:>8.0f}{mx:>8.0f}")

    # PDF 需要已核准的單：送一張、核准，再量測輸出
    r = new_permit().json()["permit"]
    manager.post(BASE + f"/api/permits/{r['id']}/approve", json={"version": r["version"]}, headers=csrf(manager)).raise_for_status()
    med, p95, mx = timed(lambda: applicant.get(BASE + f"/api/permits/{r['id']}/pdf"), n=min(N, 15))
    worst = max(worst, mx)
    print(f"{'輸出放行單 PDF（含條碼、中文字型）':<34}{med:>8.0f}{p95:>8.0f}{mx:>8.0f}")

    # 並行：多人同時查詢
    mix = [cases[0][1], cases[1][1], cases[3][1], cases[5][1], cases[10][1], cases[12][1], cases[13][1], cases[14][1]]
    sessions_lock = threading.Lock()
    results: list[float] = []
    errors: list[str] = []

    def worker(k: int):
        local = []
        for i in range(24):
            fn = mix[(k + i) % len(mix)]
            t = time.perf_counter()
            try:
                resp = fn()
                if resp.status_code >= 400:
                    errors.append(str(resp.status_code))
            except Exception as e:  # noqa: BLE001
                errors.append(str(e))
            local.append((time.perf_counter() - t) * 1000)
        with sessions_lock:
            results.extend(local)

    start = time.perf_counter()
    threads = [threading.Thread(target=worker, args=(k,)) for k in range(USERS)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    elapsed = time.perf_counter() - start
    results.sort()
    print(f"\n並行 {USERS} 人、共 {len(results)} 次查詢：{len(results) / elapsed:.0f} 次／秒，"
          f"中位數 {statistics.median(results):.0f} 毫秒，95% {results[int(len(results) * 0.95)]:.0f} 毫秒，"
          f"最大 {results[-1]:.0f} 毫秒，錯誤 {len(errors)} 次")
    worst = max(worst, results[-1])
    print(f"\n最慢的一次回應：{worst:.0f} 毫秒（目標 3,000 毫秒以內）：{'達成' if worst < 3000 and not errors else '未達成'}")
    return 0 if worst < 3000 and not errors else 1


if __name__ == "__main__":
    sys.exit(main())
