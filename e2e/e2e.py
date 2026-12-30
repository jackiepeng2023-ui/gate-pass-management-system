#!/usr/bin/env python3
"""
出廠放行單電子化作業系統：瀏覽器端對端測試（Playwright）。

以真實瀏覽器走完五種身分的完整流程：
  經辦填單 → 存草稿 → 送審 → 主管核准／退回 → 經辦修改重送 → 列印 PDF
  → 警衛掃碼逐項查驗、確認出廠、重複掃描、退回 → 紙本補登 → 總務統計、授權、稽核、設定
  → 密碼錯誤鎖定與解除

執行前提：系統已啟動並載入示範組織（DEMO_DATA=true）。
  pip install -r requirements.txt && playwright install chromium
  E2E_BASE_URL=http://127.0.0.1:8080 E2E_PASSWORD=<示範帳號初始密碼> python3 e2e.py [截圖輸出目錄]
"""
import os
import re
import sys
import time
from pathlib import Path

from playwright.sync_api import Page, expect, sync_playwright

BASE = os.environ.get("E2E_BASE_URL", "http://127.0.0.1:8080").rstrip("/")
PASSWORD = os.environ.get("E2E_PASSWORD", "")
OUT = Path(sys.argv[1] if len(sys.argv) > 1 else "screenshots")
ATTACHMENT = os.environ.get("E2E_ATTACHMENT", str(Path(__file__).parent / "fixtures" / "paper-slip.png"))

APPLICANT, MANAGER2, MANAGER1, GUARD, ADMIN, OTHER = "1001", "2002", "2001", "3001", "4001", "1003"

results: list[tuple[str, bool, str]] = []
console_problems: list[str] = []


def check(name: str, ok: bool, detail: str = "") -> None:
    results.append((name, bool(ok), detail))
    print(("  通過  " if ok else "  失敗  ") + name + (f"　{detail}" if detail and not ok else ""), flush=True)


def shot(page: Page, name: str, full: bool = False) -> None:
    """擷取畫面。full=True 時把視窗拉到與內容等高再擷取，側邊選單與頂端列才會是實際使用時的樣子。"""
    page.wait_for_timeout(400)
    size = page.viewport_size
    if full and size:
        height = page.evaluate("Math.max(document.documentElement.scrollHeight, document.body.scrollHeight)")
        if height > size["height"]:
            page.set_viewport_size({"width": size["width"], "height": min(int(height), 5000)})
            page.evaluate("window.scrollTo(0, 0)")
            page.wait_for_timeout(300)
    page.screenshot(path=str(OUT / f"{name}.png"))
    if full and size:
        page.set_viewport_size(size)


def new_page(pw, width=1440, height=900, mobile=False):
    browser = pw.chromium.launch(args=["--no-proxy-server"])
    ctx = browser.new_context(
        viewport={"width": width, "height": height},
        locale="zh-TW",
        timezone_id="Asia/Taipei",
        is_mobile=mobile,
        has_touch=mobile,
    )
    page = ctx.new_page()
    page.set_default_timeout(15000)

    def on_console(m):
        if m.type in ("error", "warning"):
            text = m.text
            # 登入失敗、權限不足等預期中的 4xx 回應會出現在主控台，不算程式錯誤
            if "Failed to load resource" in text and re.search(r"status of 4\d\d", text):
                return
            console_problems.append(f"[{m.type}] {page.url} :: {text[:300]}")

    page.on("console", on_console)
    page.on("pageerror", lambda e: console_problems.append(f"[pageerror] {page.url} :: {str(e)[:300]}"))
    return browser, page


def login(page: Page, emp: str, password: str | None = None) -> None:
    page.goto(BASE + "/login")
    page.get_by_label("員工帳號").fill(emp)
    page.get_by_label("密碼").fill(PASSWORD if password is None else password)
    page.get_by_role("button", name="登入").click()


def login_ok(page: Page, emp: str) -> None:
    login(page, emp)
    page.wait_for_url(lambda u: "/login" not in u)
    page.wait_for_load_state("networkidle")


def logout(page: Page) -> None:
    page.locator(".side-foot button").click()
    page.wait_for_url("**/login")


def select(page: Page, label: str, option: str) -> None:
    """操作下拉選單：點開後，在「這個欄位自己的」選單裡選取文字相符的選項。

    以欄位的 id 找到對應的選單，避免上一個選單的收合動畫還沒結束時點到舊選單。
    """
    box = page.get_by_label(label, exact=True)
    box.click()
    if box.get_attribute("readonly") is None:
        box.fill(option)  # 可搜尋的選單（例如單位）：選項多時只會畫出看得到的幾筆，先輸入文字篩選
    list_id = f"{box.get_attribute('id')}_list"
    popup = page.locator(f'.ant-select-dropdown:has([id="{list_id}"])')
    popup.locator(".ant-select-item-option").filter(has_text=option).first.click()


def toast(page: Page, text: str) -> None:
    expect(page.locator(".ant-message").get_by_text(re.compile(text)).first).to_be_visible()


def fill_permit(page: Page, recipient: str, items: list[tuple], purpose: str = "出貨", remark: str = "",
                kind: str = "廠商", phone: str = "04-2345-6789", approver: str = "李建國") -> None:
    select(page, "攜出對象類別", kind)
    page.get_by_label("攜出對象名稱").fill(recipient)
    page.get_by_label("聯絡電話").fill(phone)
    page.get_by_label("事由").fill(purpose)
    page.keyboard.press("Escape")
    if remark:
        page.get_by_label("備註", exact=True).fill(remark)
    for i, (name, spec, qty, unit) in enumerate(items, start=1):
        if i > 1:
            page.get_by_role("button", name="新增貨品").click()
        page.get_by_label(f"第 {i} 項貨品名稱").fill(name)
        page.get_by_label(f"第 {i} 項規格").fill(spec)
        page.get_by_label(f"第 {i} 項數量").fill(str(qty))
        select(page, f"第 {i} 項單位", unit)
    if approver:
        select(page, "核准主管", approver)


def submit_permit(page: Page) -> tuple[int, str]:
    page.get_by_role("button", name="送出申請").click()
    page.wait_for_url(re.compile(r"/permits/\d+$"))
    page.wait_for_load_state("networkidle")
    pid = int(page.url.rsplit("/", 1)[1])
    no = page.locator(".slip .permit-no").first.inner_text().strip()
    return pid, no


def create_permit(page: Page, recipient: str, items: list[tuple], **kw) -> tuple[int, str]:
    page.goto(BASE + "/permits/new")
    page.wait_for_load_state("networkidle")
    fill_permit(page, recipient, items, **kw)
    return submit_permit(page)


def scan(page: Page, permit_no: str, fast: bool = True) -> None:
    """模擬條碼槍：快速輸入整串單號後送出 Enter。"""
    box = page.get_by_label("放行單單號")
    box.click()
    with page.expect_response(lambda r: "/api/gate/lookup" in r.url):
        page.keyboard.type(permit_no, delay=4 if fast else 90)
        page.keyboard.press("Enter")
    page.locator(".verdict").wait_for()
    page.wait_for_timeout(200)


def main() -> int:
    if not PASSWORD:
        print("請以環境變數 E2E_PASSWORD 提供示範帳號的初始密碼。")
        return 2
    OUT.mkdir(parents=True, exist_ok=True)
    started = time.time()
    with sync_playwright() as pw:
        browser, page = new_page(pw)

        # ---------------------------------------------------------------- 登入畫面與錯誤處理
        print("登入")
        page.goto(BASE + "/login")
        page.wait_for_load_state("networkidle")
        shot(page, "01-登入")
        page.goto(BASE + "/dashboard")
        page.wait_for_url("**/login")
        check("未登入開啟內頁會被導回登入畫面", "/login" in page.url)
        login(page, APPLICANT, "wrong-password-1")
        alert = page.get_by_role("alert")
        expect(alert).to_be_visible()
        check("密碼錯誤顯示訊息與剩餘次數", "再錯" in alert.inner_text(), alert.inner_text())
        shot(page, "02-登入-密碼錯誤")

        # ---------------------------------------------------------------- 經辦：草稿、送審
        print("經辦")
        login_ok(page, APPLICANT)
        check("經辦登入後進入經辦工作台", page.url.endswith("/dashboard"))
        expect(page.get_by_role("heading", name=re.compile("您好"))).to_be_visible()
        check("經辦看不到主管簽核、出廠查驗、管理選單",
              page.locator(".side-nav").get_by_text("主管簽核").count() == 0
              and page.locator(".side-nav").get_by_text("出廠查驗").count() == 0
              and page.locator(".side-nav").get_by_text("授權管理").count() == 0)

        page.goto(BASE + "/permits/new")
        page.wait_for_load_state("networkidle")
        page.get_by_role("button", name="送出申請").click()
        expect(page.get_by_text("請填寫攜出對象名稱")).to_be_visible()
        check("必填欄位未填時不能送出，逐欄顯示原因",
              page.get_by_text("請選擇攜出對象類別").is_visible() and page.get_by_text("請填寫貨品名稱").is_visible())
        shot(page, "03-新增放行單-必填檢核", full=True)

        page.goto(BASE + "/permits/new")
        page.wait_for_load_state("networkidle")
        fill_permit(page, "大同物流有限公司",
                    [("伺服器主機", "Dell R760", 2, "台"), ("網路交換器", "24 埠", 4, "台"), ("電源線", "1.8 m", 12, "條")],
                    remark="含原廠包裝箱，送修後歸還")
        shot(page, "04-新增放行單-填寫", full=True)
        page.get_by_role("button", name="儲存草稿").click()
        dialog = page.get_by_role("dialog")
        expect(dialog.get_by_label("草稿名稱")).to_have_value(re.compile("大同物流"))
        dialog.get_by_role("button", name="儲存草稿").click()
        page.wait_for_url("**/drafts")
        expect(page.get_by_role("cell", name=re.compile("大同物流")).first).to_be_visible()
        check("可儲存草稿，草稿列在「我的草稿」", True)
        shot(page, "05-我的草稿")

        page.get_by_role("button", name="編輯").first.click()
        page.wait_for_url(re.compile(r"draft=\d+"))
        page.wait_for_load_state("networkidle")
        expect(page.get_by_label("攜出對象名稱")).to_have_value("大同物流有限公司")
        expect(page.get_by_label("第 3 項貨品名稱")).to_have_value("電源線")
        check("由草稿帶回全部欄位與貨品明細", True)
        p1, no1 = submit_permit(page)
        check("送審後立即取得單號（字軌＋日期＋流水號）", bool(re.fullmatch(r"[A-Z]{1,6}\d{8}\d{4}", no1)), no1)
        expect(page.locator(".slip .stamp")).to_have_text("待簽核")
        check("送審後狀態為「待簽核」", True)
        check("待簽核的單不能列印 PDF（尚未核准）", page.get_by_role("link", name=re.compile("PDF")).count() == 0)
        shot(page, "06-放行單-待簽核", full=True)
        page.goto(BASE + "/drafts")
        page.wait_for_load_state("networkidle")
        check("草稿送審後自動移除", page.get_by_role("cell", name=re.compile("大同物流")).count() == 0)

        p2, no2 = create_permit(page, "宏遠精密工業", [("沖壓模具", "MV-2208", 1, "組")], purpose="外修", remark="模具外修")
        p3, no3 = create_permit(page, "林先生", [("筆記型電腦", "ThinkPad T14", 3, "台")], kind="員工", purpose="借用")
        p4, no4 = create_permit(page, "順豐快遞", [("樣品", "線束樣品 A", 20, "條")], purpose="樣品")
        check("流水號連續遞增", int(no2[-4:]) == int(no1[-4:]) + 1 and int(no4[-4:]) == int(no1[-4:]) + 3, f"{no1} {no2} {no3} {no4}")

        page.get_by_role("button", name="撤回").click()
        page.get_by_role("dialog").get_by_role("textbox").fill("客戶改期，暫不出貨")
        page.get_by_role("dialog").get_by_role("button", name="撤回").click()
        expect(page.locator(".slip .stamp")).to_have_text("已撤回")
        check("經辦可撤回尚未核准的單", True)
        logout(page)

        # ---------------------------------------------------------------- 主管：核准、退回
        print("主管")
        login_ok(page, MANAGER2)
        page.goto(BASE + "/approvals")
        page.wait_for_load_state("networkidle")
        rows = page.locator(".ant-table-tbody tr.ant-table-row")
        expect(rows.filter(has_text=no1)).to_have_count(1)
        check("主管簽核只列出指定給自己的待簽核單",
              rows.filter(has_text=no2).count() == 1 and rows.filter(has_text=no3).count() == 1
              and rows.filter(has_text=no4).count() == 0)
        shot(page, "07-主管簽核-待審核")

        rows.filter(has_text=no1).get_by_role("button", name="核准").click()
        shot(page, "08-主管簽核-核准確認")
        page.get_by_role("dialog").get_by_role("button", name="核准").click()
        toast(page, f"{no1} 已核准")
        check("主管核准", True)

        rows.filter(has_text=no2).get_by_role("button", name="退回").click()
        page.get_by_role("dialog").get_by_role("button", name="退回").click()
        expect(page.get_by_role("dialog").get_by_text(re.compile("請填寫"))).to_be_visible()
        check("退回必須填寫原因", True)
        page.get_by_role("dialog").get_by_role("textbox").fill("請補上模具編號與預計歸還日期")
        page.get_by_role("dialog").get_by_role("button", name="退回").click()
        toast(page, f"{no2} 已退回")
        check("主管退回並填寫原因", True)

        page.locator(".ant-table-tbody tr.ant-table-row").filter(has_text=no3).get_by_role("link", name="查看").click()
        page.wait_for_url(re.compile(rf"/permits/{p3}$"))
        page.get_by_role("button", name="核准").click()
        page.get_by_role("dialog").get_by_role("button", name="核准").click()
        expect(page.locator(".slip .stamp")).to_have_text("已核准")
        check("主管可在單據畫面核准", True)
        r = page.request.get(f"{BASE}/api/gate/overview")
        check("主管不能使用警衛查驗功能（403）", r.status == 403, str(r.status))
        logout(page)

        # ---------------------------------------------------------------- 經辦：退回後修改重送、列印
        print("經辦：修改重送與列印")
        login_ok(page, APPLICANT)
        shot(page, "09-經辦工作台")
        page.goto(f"{BASE}/permits/{p2}")
        page.wait_for_load_state("networkidle")
        expect(page.get_by_text("請補上模具編號與預計歸還日期").first).to_be_visible()
        check("經辦看得到主管的退回原因", True)
        shot(page, "10-放行單-主管退回", full=True)
        page.get_by_role("button", name="修改重送").click()
        page.wait_for_url(re.compile(r"/edit$"))
        page.wait_for_load_state("networkidle")
        page.get_by_label("備註", exact=True).fill("模具編號 MV-2208-03，預計 2027-01-15 歸還")
        page.get_by_role("button", name="重新送審").click()
        page.wait_for_url(re.compile(rf"/permits/{p2}$"))
        expect(page.locator(".slip .stamp")).to_have_text("待簽核")
        check("退回後修改原單重送，單號不變", page.locator(".slip .permit-no").first.inner_text().strip() == no2)

        page.goto(f"{BASE}/permits/{p1}")
        page.wait_for_load_state("networkidle")
        shot(page, "11-放行單-已核准", full=True)
        pdf = page.request.get(f"{BASE}/api/permits/{p1}/pdf")
        ok_pdf = pdf.status == 200 and pdf.body()[:5] == b"%PDF-"
        check("已核准的單可產生 PDF", ok_pdf, str(pdf.status))
        if ok_pdf:
            (OUT / f"{no1}.pdf").write_bytes(pdf.body())
        r = page.request.get(f"{BASE}/api/permits/{p2}/pdf")
        check("未核准的單不能產生 PDF（409）", r.status == 409, str(r.status))

        page.goto(BASE + "/history")
        page.wait_for_load_state("networkidle")
        expect(page.locator(".ant-table-tbody").get_by_text(no1)).to_be_visible()
        shot(page, "12-歷史查詢")
        logout(page)

        login_ok(page, MANAGER2)
        page.goto(BASE + "/approvals")
        page.wait_for_load_state("networkidle")
        page.locator(".ant-table-tbody tr.ant-table-row").filter(has_text=no2).get_by_role("button", name="核准").click()
        page.get_by_role("dialog").get_by_role("button", name="核准").click()
        toast(page, f"{no2} 已核准")
        logout(page)

        # ---------------------------------------------------------------- 警衛：查驗
        print("警衛")
        login_ok(page, GUARD)
        check("警衛登入後直接進入出廠查驗", page.url.endswith("/gate"), page.url)
        expect(page.get_by_label("放行單單號")).to_be_focused()
        check("查驗畫面的輸入框自動取得焦點（可直接掃描）", True)
        shot(page, "13-出廠查驗")

        scan(page, no1)
        expect(page.locator(".verdict[data-tone=success]")).to_contain_text("可放行")
        check("掃描已核准的單：顯示可放行與貨品明細", page.locator(".check-list li").count() == 3)
        shot(page, "14-出廠查驗-可放行", full=True)
        btn = page.locator(".gate-actions").get_by_role("button").first
        check("未逐項核對前不能確認出廠", btn.is_disabled() and "請逐項核對" in btn.inner_text(), btn.inner_text())
        for box in page.locator(".check-list input[type=checkbox]").all():
            box.check()
        shot(page, "15-出廠查驗-逐項核對完成", full=True)
        page.get_by_role("button", name="確認出廠").click()
        page.get_by_role("dialog").get_by_role("button", name="確認出廠").click()
        toast(page, f"{no1} 已確認出廠")
        expect(page.locator(".verdict[data-tone=warning]")).to_contain_text("已出廠")
        check("警衛確認出廠，單據變為已出廠", True)
        shot(page, "16-出廠查驗-已出廠", full=True)

        scan(page, no1)
        expect(page.locator(".verdict[data-tone=warning]")).to_contain_text("已出廠")
        check("重複掃描已出廠的單：提示已出廠，不能再次放行", page.locator(".gate-actions").count() == 0)

        # 連續快速掃兩張（前一張還沒查完就掃下一張）：兩張都要送出，畫面顯示最後一張
        page.get_by_label("放行單單號").click()
        page.keyboard.type(no1, delay=3)
        page.keyboard.press("Enter")
        page.keyboard.type(no2, delay=3)
        page.keyboard.press("Enter")
        expect(page.locator(".panel .panel-head .permit-no").first).to_have_text(no2)
        expect(page.locator(".verdict[data-tone=success]")).to_be_visible()
        expect(page.get_by_label("放行單單號")).to_have_value("")
        check("連續快速掃描兩張：不會漏掉或黏在一起，畫面顯示最後一張", True)

        scan(page, no3)
        page.get_by_role("button", name="貨品不符，退回經辦").click()
        page.get_by_role("dialog").get_by_role("textbox").fill("實際為 4 台，單上為 3 台")
        page.get_by_role("dialog").get_by_role("button", name="退回經辦").click()
        toast(page, f"{no3} 已退回經辦")
        expect(page.locator(".verdict[data-tone=error]")).to_be_visible()
        check("警衛查驗不符可退回經辦並填寫原因", True)
        shot(page, "17-出廠查驗-退回", full=True)

        scan(page, no4, fast=False)
        expect(page.locator(".verdict[data-tone=error]")).to_be_visible()
        check("未核准（已撤回）的單：不得放行，也不顯示明細", page.locator(".check-list").count() == 0)
        scan(page, "ER209901019999", fast=False)
        expect(page.locator(".verdict[data-tone=error]")).to_contain_text("查無此單")
        check("不存在的單號：查無此單", True)
        shot(page, "18-出廠查驗-查無此單")

        r = page.request.get(f"{BASE}/api/permits?scope=all")
        check("警衛不能查詢全部單據（403）", r.status == 403, str(r.status))
        r = page.request.get(f"{BASE}/api/admin/stats")
        check("警衛不能使用管理功能（403）", r.status == 403, str(r.status))
        logout(page)

        # ---------------------------------------------------------------- 警衛退回後，經辦重送
        login_ok(page, APPLICANT)
        page.goto(f"{BASE}/permits/{p3}")
        page.wait_for_load_state("networkidle")
        expect(page.get_by_text("實際為 4 台，單上為 3 台").first).to_be_visible()
        check("經辦看得到警衛的退回原因", True)
        shot(page, "19-放行單-警衛退回", full=True)

        # ---------------------------------------------------------------- 紙本補登
        print("紙本補登")
        page.goto(BASE + "/paper")
        page.wait_for_load_state("networkidle")
        page.get_by_role("tab", name="新增紙本補登").click()
        serial = "P-" + time.strftime("%Y%m%d-%H%M%S")
        page.get_by_label("紙本單號").fill(serial)
        fill_permit(page, "台中精機", [("量測治具", "JIG-88", 2, "組")], purpose="外修", approver="")
        select(page, "審核主管", "陳大華")
        page.locator("input[type=file]").set_input_files(ATTACHMENT)
        shot(page, "20-紙本補登-填寫", full=True)
        page.get_by_role("button", name="送出補登").click()
        page.wait_for_url(re.compile(r"/permits/\d+$"))
        page.wait_for_load_state("networkidle")
        paper_id = int(page.url.rsplit("/", 1)[1])
        paper_no = page.locator(".slip .permit-no").first.inner_text().strip()
        check("紙本補登送審並取得系統單號", bool(re.fullmatch(r"[A-Z]{1,6}\d{12}", paper_no)), paper_no)
        expect(page.get_by_text(re.compile("SHA-256")).first).to_be_visible()
        shot(page, "21-紙本補登單-待審核", full=True)
        logout(page)

        login_ok(page, MANAGER1)
        page.goto(BASE + "/approvals")
        page.wait_for_load_state("networkidle")
        page.locator(".ant-table-tbody tr.ant-table-row").filter(has_text=paper_no).get_by_role("button", name="審核通過").click()
        page.get_by_role("dialog").get_by_role("button", name="審核通過").click()
        toast(page, f"{paper_no} 已審核留存")
        page.goto(f"{BASE}/permits/{paper_id}")
        page.wait_for_load_state("networkidle")
        check("紙本補登經主管審核後留存", page.locator(".slip .stamp").inner_text().strip() == "已留存")
        shot(page, "22-紙本補登單-已留存", full=True)
        logout(page)

        # ---------------------------------------------------------------- 總務／系統管理員
        print("總務與系統管理")
        login_ok(page, ADMIN)
        page.goto(BASE + "/admin/overview")
        page.wait_for_load_state("networkidle")
        expect(page.locator(".viz svg").first).to_be_visible()
        shot(page, "23-統計", full=True)
        page.locator(".viz").first.locator("rect.hit[aria-label^='" + time.strftime("%Y") + "']").nth(7).hover()
        expect(page.locator(".viz-tip")).to_be_visible()
        check("統計圖表滑鼠移上去會顯示當日數字", True)
        shot(page, "24-統計-滑鼠提示")
        page.goto(BASE + "/admin/overdue")
        page.wait_for_load_state("networkidle")
        shot(page, "25-逾期彙整", full=True)
        page.goto(BASE + "/history")
        page.wait_for_load_state("networkidle")
        check("總務可查詢全公司單據", page.locator(".ant-table-tbody").get_by_text(no1).count() > 0)
        shot(page, "26-歷史查詢-總務")
        page.goto(BASE + "/admin/audit")
        page.wait_for_load_state("networkidle")
        page.get_by_role("button", name="驗證完整性").click()
        expect(page.get_by_text("稽核日誌完整，未發現竄改")).to_be_visible()
        check("稽核日誌雜湊鏈驗證通過", True)
        shot(page, "27-稽核日誌", full=True)
        page.goto(BASE + "/admin/settings")
        page.wait_for_load_state("networkidle")
        shot(page, "28-系統設定", full=True)
        logout(page)

        # ---------------------------------------------------------------- 帳號鎖定與解除
        print("帳號鎖定")
        for i in range(4):
            login(page, OTHER, f"wrong-{i}")
            expect(page.get_by_role("alert")).to_be_visible()
            page.wait_for_timeout(200)
        text = page.get_by_role("alert").inner_text()
        check("連續錯誤超過 3 次後帳號鎖定", "鎖定" in text, text)
        shot(page, "29-登入-帳號鎖定")
        login(page, OTHER)
        expect(page.get_by_role("alert")).to_be_visible()
        check("鎖定期間即使密碼正確也不能登入", "/login" in page.url and "鎖定" in page.get_by_role("alert").inner_text())

        login_ok(page, ADMIN)
        page.goto(BASE + "/admin/users")
        page.wait_for_load_state("networkidle")
        row = page.locator(".ant-table-tbody tr.ant-table-row").filter(has_text=OTHER)
        expect(row.get_by_text(re.compile("鎖定至"))).to_be_visible()
        shot(page, "30-授權管理", full=True)
        row.get_by_role("button", name="設定授權").click()
        shot(page, "31-授權管理-設定授權")
        page.get_by_role("dialog").get_by_role("button", name="取消").click()
        row.get_by_role("button", name="解除鎖定").click()
        toast(page, "已解除")
        page.goto(BASE + "/admin/audit")
        page.wait_for_load_state("networkidle")
        page.get_by_role("tab", name="登入紀錄").click()
        expect(page.get_by_text("帳號鎖定中").first).to_be_visible()
        check("系統管理員可查看登入紀錄（含失敗與鎖定的嘗試）", page.get_by_text("帳號或密碼錯誤").count() >= 3)
        shot(page, "35-登入紀錄", full=True)
        logout(page)
        login_ok(page, OTHER)
        check("管理者解除鎖定後可立即登入", "/login" not in page.url)
        r = page.request.get(f"{BASE}/api/permits/{p1}")
        check("其他單位的經辦看不到別人的放行單（404）", r.status == 404, str(r.status))
        logout(page)
        browser.close()

        # ---------------------------------------------------------------- 行動裝置（警衛在崗哨用平板或手機）
        print("行動裝置")
        browser, page = new_page(pw, width=390, height=844, mobile=True)
        login_ok(page, GUARD)
        scan(page, no2)
        expect(page.locator(".verdict[data-tone=success]")).to_be_visible()
        overflow = page.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth")
        check("手機寬度下查驗畫面沒有水平捲動", overflow <= 1, f"超出 {overflow}px")
        shot(page, "32-手機-出廠查驗", full=True)
        browser.close()
        browser, page = new_page(pw, width=390, height=844, mobile=True)
        login_ok(page, APPLICANT)
        overflow = page.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth")
        check("手機寬度下經辦工作台沒有水平捲動", overflow <= 1, f"超出 {overflow}px")
        shot(page, "33-手機-經辦工作台", full=True)
        page.goto(BASE + "/permits/new")
        page.wait_for_load_state("networkidle")
        shot(page, "34-手機-新增放行單", full=True)
        browser.close()

    check("瀏覽器主控台沒有錯誤或警告", not console_problems, "；".join(console_problems[:5]))
    failed = [r for r in results if not r[1]]
    print(f"\n共 {len(results)} 項檢查，通過 {len(results) - len(failed)} 項，失敗 {len(failed)} 項，用時 {time.time() - started:.0f} 秒")
    for name, _, detail in failed:
        print(f"  失敗：{name}　{detail}")
    for line in console_problems[:20]:
        print("  主控台：" + line)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
