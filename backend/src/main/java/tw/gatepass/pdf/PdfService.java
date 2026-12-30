package tw.gatepass.pdf;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import org.openpdf.text.Document;
import org.openpdf.text.DocumentException;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.Image;
import org.openpdf.text.PageSize;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.Rectangle;
import org.openpdf.text.pdf.Barcode;
import org.openpdf.text.pdf.Barcode128;
import org.openpdf.text.pdf.BaseFont;
import org.openpdf.text.pdf.PdfContentByte;
import org.openpdf.text.pdf.PdfGState;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfPageEventHelper;
import org.openpdf.text.pdf.PdfWriter;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tw.gatepass.common.Texts;
import tw.gatepass.permit.PermitDtos.Item;
import tw.gatepass.permit.PermitDtos.Permit;
import tw.gatepass.permit.PermitStatus;

/**
 * 放行單 PDF（FR-02）：伺服器端產生，內含唯一單號與 Code 128 一維條碼，可下載或在瀏覽器分頁開啟列印。
 * 內嵌 Noto Sans TC 字型（SIL OFL 授權），任何電腦開啟或列印，中文都不會缺字。
 * 只有已核准的單可以列印；已出廠的單重印時會加上浮水印，避免被拿來當出廠憑證。
 */
@Service
public class PdfService {

    private static final Color INK = new Color(0x1F, 0x29, 0x37);
    private static final Color MUTED = new Color(0x6B, 0x72, 0x80);
    private static final Color LINE = new Color(0xC9, 0xD1, 0xDB);
    private static final Color SHADE = new Color(0xF1, 0xF4, 0xF8);

    private final BaseFont regular;
    private final BaseFont bold;
    private final ZoneId zone;

    public PdfService(ZoneId zone) throws IOException, DocumentException {
        this.zone = zone;
        this.regular = load("fonts/NotoSansTC-Regular.ttf");
        this.bold = load("fonts/NotoSansTC-Bold.ttf");
    }

    private static BaseFont load(String path) throws IOException, DocumentException {
        byte[] bytes = new ClassPathResource(path).getContentAsByteArray();
        String name = path.substring(path.lastIndexOf('/') + 1);
        return BaseFont.createFont(name, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, bytes, null);
    }

    private Font f(float size) {
        return new Font(regular, size, Font.NORMAL, INK);
    }

    private Font fb(float size) {
        return new Font(bold, size, Font.NORMAL, INK);
    }

    private Font muted(float size) {
        return new Font(regular, size, Font.NORMAL, MUTED);
    }

    public byte[] render(Permit p, String companyName, String printedBy, Instant printedAt) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            Document doc = new Document(PageSize.A4, 40, 40, 36, 54);
            PdfWriter writer = PdfWriter.getInstance(doc, out);
            writer.setPageEvent(new Decorations(watermark(p), "本單由出廠放行單電子化作業系統產生　｜　列印："
                    + printedBy + "　" + Texts.dateTime(printedAt, zone)));
            doc.addTitle("出廠放行單 " + p.permitNo());
            doc.addAuthor(companyName);
            doc.addCreator("出廠放行單電子化作業系統");
            doc.open();

            doc.add(header(p, companyName, writer.getDirectContent()));
            doc.add(infoGrid(p));
            doc.add(itemsTable(p));
            doc.add(signOff(p));
            doc.add(notes(p));

            doc.close();
            return out.toByteArray();
        } catch (DocumentException e) {
            throw new IllegalStateException("產生放行單 PDF 失敗", e);
        }
    }

    /**
     * 只有已核准的單會輸出沒有浮水印的版本。
     * 未核准的狀態在進入這裡之前就會被擋下（見 PermitService.printable）；這裡仍逐一標示，多一層保護。
     */
    private static String watermark(Permit p) {
        return switch (p.status()) {
            case PENDING -> "尚未核准　不得放行";
            case RETURNED -> "已退回　不得放行";
            case CANCELLED -> "已撤回／作廢";
            case EXPIRED -> "已逾期失效";
            case EXITED -> "已 出 廠";
            case APPROVED -> null;
        };
    }

    // ------------------------------------------------------------------ 版面區塊

    private PdfPTable header(Permit p, String companyName, PdfContentByte cb) throws DocumentException {
        PdfPTable t = new PdfPTable(new float[]{3f, 2.4f});
        t.setWidthPercentage(100);

        PdfPCell left = new PdfPCell();
        left.setBorder(Rectangle.NO_BORDER);
        left.setPadding(0);
        left.addElement(new Paragraph(companyName, muted(11)));
        Paragraph title = new Paragraph("出廠放行單", fb(24));
        title.setSpacingBefore(2);
        left.addElement(title);
        Paragraph status = new Paragraph("狀態：" + p.statusLabel()
                + (p.revision() > 1 ? "　（第 " + p.revision() + " 次送審）" : ""), f(10.5f));
        status.setSpacingBefore(6);
        left.addElement(status);
        t.addCell(left);

        Barcode128 code = new Barcode128();
        code.setCodeType(Barcode.CODE128);
        code.setCode(p.permitNo());
        code.setX(1.15f);
        code.setBarHeight(40f);
        code.setFont(regular);
        code.setSize(10f);
        code.setBaseline(11f);
        Image img = code.createImageWithBarcode(cb, Color.BLACK, Color.BLACK);
        img.setAlignment(Element.ALIGN_RIGHT);
        PdfPCell right = new PdfPCell();
        right.setBorder(Rectangle.NO_BORDER);
        // 條碼左右各留足夠的空白區，掃描器才能辨識起訖
        right.setPaddingLeft(14);
        right.setPaddingRight(14);
        right.setPaddingTop(6);
        right.setHorizontalAlignment(Element.ALIGN_RIGHT);
        right.addElement(img);
        t.addCell(right);
        t.setSpacingAfter(10);
        return t;
    }

    private PdfPCell label(String text) {
        PdfPCell c = new PdfPCell(new Phrase(text, muted(9.5f)));
        c.setBackgroundColor(SHADE);
        c.setBorderColor(LINE);
        c.setPadding(6);
        c.setVerticalAlignment(Element.ALIGN_MIDDLE);
        return c;
    }

    private PdfPCell value(String text, int colspan) {
        PdfPCell c = new PdfPCell(new Phrase(text == null || text.isBlank() ? "—" : text, f(10.5f)));
        c.setBorderColor(LINE);
        c.setPadding(6);
        c.setColspan(colspan);
        c.setVerticalAlignment(Element.ALIGN_MIDDLE);
        return c;
    }

    private PdfPTable infoGrid(Permit p) throws DocumentException {
        PdfPTable t = new PdfPTable(new float[]{1.1f, 2.6f, 1.1f, 2.6f});
        t.setWidthPercentage(100);
        Map<String, String> rows = new LinkedHashMap<>();
        rows.put("放行單號", p.permitNo());
        rows.put("申請日期", String.valueOf(p.applyDate()));
        rows.put("申請人", p.applicantName() + "（" + p.applicantEmpNo() + "）");
        rows.put("申請單位", p.deptName());
        rows.put("攜出對象", p.recipientTypeLabel() + "　" + p.recipientName());
        rows.put("聯絡電話", p.recipientPhone());
        rows.put("預計出廠日期", String.valueOf(p.expectedExitDate()));
        rows.put("事由", p.purpose());
        rows.forEach((k, v) -> {
            t.addCell(label(k));
            t.addCell(value(v, 1));
        });
        t.addCell(label("備註"));
        t.addCell(value(p.remark(), 3));
        t.setSpacingAfter(12);
        return t;
    }

    private PdfPTable itemsTable(Permit p) throws DocumentException {
        PdfPTable t = new PdfPTable(new float[]{0.7f, 3.2f, 2.6f, 1.1f, 0.9f, 2.2f});
        t.setWidthPercentage(100);
        t.setHeaderRows(1);
        for (String h : new String[]{"項次", "貨品名稱", "規格／型號", "數量", "單位", "備註"}) {
            PdfPCell c = new PdfPCell(new Phrase(h, fb(10)));
            c.setBackgroundColor(SHADE);
            c.setBorderColor(LINE);
            c.setPadding(6);
            c.setHorizontalAlignment(Element.ALIGN_CENTER);
            t.addCell(c);
        }
        Map<String, java.math.BigDecimal> totals = new LinkedHashMap<>();
        for (Item it : p.items()) {
            t.addCell(cell(String.valueOf(it.lineNo()), Element.ALIGN_CENTER));
            t.addCell(cell(it.name(), Element.ALIGN_LEFT));
            t.addCell(cell(it.spec() == null ? "" : it.spec(), Element.ALIGN_LEFT));
            t.addCell(cell(it.quantity().toPlainString(), Element.ALIGN_RIGHT));
            t.addCell(cell(it.unit(), Element.ALIGN_CENTER));
            t.addCell(cell(it.remark() == null ? "" : it.remark(), Element.ALIGN_LEFT));
            totals.merge(it.unit(), it.quantity(), java.math.BigDecimal::add);
        }
        // 不同單位分開合計，不把「件」和「箱」加在一起
        StringBuilder sum = new StringBuilder("合計　" + p.items().size() + " 項：");
        totals.forEach((unit, q) -> sum.append(q.stripTrailingZeros().toPlainString()).append(' ').append(unit)
                .append('、'));
        sum.setLength(sum.length() - 1);
        PdfPCell total = new PdfPCell(new Phrase(sum.toString(), fb(10)));
        total.setColspan(6);
        total.setBorderColor(LINE);
        total.setPadding(6);
        total.setHorizontalAlignment(Element.ALIGN_RIGHT);
        t.addCell(total);
        t.setSpacingAfter(14);
        return t;
    }

    private PdfPCell cell(String text, int align) {
        PdfPCell c = new PdfPCell(new Phrase(text, f(10.5f)));
        c.setBorderColor(LINE);
        c.setPadding(6);
        c.setHorizontalAlignment(align);
        c.setVerticalAlignment(Element.ALIGN_MIDDLE);
        return c;
    }

    private PdfPTable signOff(Permit p) throws DocumentException {
        PdfPTable t = new PdfPTable(new float[]{1f, 1f, 1f});
        t.setWidthPercentage(100);
        t.setKeepTogether(true);
        for (String h : new String[]{"核准主管", "警衛查驗", "攜出人簽收"}) {
            PdfPCell c = new PdfPCell(new Phrase(h, fb(10)));
            c.setBackgroundColor(SHADE);
            c.setBorderColor(LINE);
            c.setPadding(6);
            c.setHorizontalAlignment(Element.ALIGN_CENTER);
            t.addCell(c);
        }
        boolean approved = p.approvedAt() != null
                && (p.status() == PermitStatus.APPROVED || p.status() == PermitStatus.EXITED
                || p.status() == PermitStatus.EXPIRED || p.status() == PermitStatus.CANCELLED);
        String approver = approved
                ? p.approverName() + "（" + p.approverLevelLabel() + "）\n核准時間：" + Texts.dateTime(p.approvedAt(), zone)
                + "\n系統電子簽核"
                : "指定：" + p.approverName() + "（" + p.approverLevelLabel() + "）\n尚未核准";
        String guard = p.status() == PermitStatus.EXITED && p.exitedByName() != null
                ? p.exitedByName() + "\n出廠時間：" + Texts.dateTime(p.exitedAt(), zone) + "\n系統電子簽核"
                : "查驗人員：\n\n出廠時間：";
        for (String body : new String[]{approver, guard, "簽名：\n\n日期："}) {
            PdfPCell c = new PdfPCell(new Phrase(body, f(10)));
            c.setBorderColor(LINE);
            c.setPadding(8);
            c.setMinimumHeight(64);
            c.setLeading(0, 1.5f);
            t.addCell(c);
        }
        t.setSpacingAfter(10);
        return t;
    }

    private Paragraph notes(Permit p) {
        Paragraph para = new Paragraph();
        para.setLeading(16);
        if (p.status() == PermitStatus.APPROVED && p.expiresAt() != null) {
            para.add(new Phrase("有效期限：" + Texts.dateTime(p.expiresAt().minusSeconds(1), zone)
                    + " 前出廠，逾期自動失效。\n", fb(11)));
        }
        para.add(new Phrase("1. 本單請貼附於出廠貨品上，供攜出人作為出廠憑證。\n"
                + "2. 警衛以條碼或單號查詢系統內的核准內容，並逐項核對貨品與數量；實際貨品與本單不符時不得放行。\n"
                + "3. 本單內容以系統紀錄為準，塗改無效。", muted(9)));
        return para;
    }

    // ------------------------------------------------------------------ 浮水印與頁尾

    private final class Decorations extends PdfPageEventHelper {

        private final String watermark;
        private final String footer;

        Decorations(String watermark, String footer) {
            this.watermark = watermark;
            this.footer = footer;
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            Rectangle page = document.getPageSize();
            if (watermark != null) {
                PdfContentByte under = writer.getDirectContentUnder();
                under.saveState();
                PdfGState gs = new PdfGState();
                gs.setFillOpacity(0.13f);
                under.setGState(gs);
                under.setColorFill(new Color(0xB9, 0x1C, 0x1C));
                under.beginText();
                under.setFontAndSize(bold, 58);
                under.showTextAligned(Element.ALIGN_CENTER, watermark, page.getWidth() / 2, page.getHeight() / 2, 35);
                under.endText();
                under.restoreState();
            }
            PdfContentByte cb = writer.getDirectContent();
            cb.saveState();
            cb.setColorFill(MUTED);
            cb.beginText();
            cb.setFontAndSize(regular, 8.5f);
            cb.showTextAligned(Element.ALIGN_LEFT, footer, document.leftMargin(), 30, 0);
            cb.showTextAligned(Element.ALIGN_RIGHT, "第 " + writer.getPageNumber() + " 頁",
                    page.getWidth() - document.rightMargin(), 30, 0);
            cb.endText();
            cb.restoreState();
        }
    }
}
