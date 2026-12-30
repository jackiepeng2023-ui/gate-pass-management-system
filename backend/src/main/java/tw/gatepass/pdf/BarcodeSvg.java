package tw.gatepass.pdf;

import org.openpdf.text.pdf.Barcode128;

/**
 * 畫面上顯示的一維條碼（FR-02）：與 PDF 使用同一套 Code 128 編碼，輸出為 SVG。
 * 向量格式，放大、列印都不失真。
 */
public final class BarcodeSvg {

    private BarcodeSvg() {}

    /** 條碼左右的空白區（quiet zone），單位為模組寬；Code 128 規範至少 10 個模組。 */
    private static final int QUIET = 12;
    private static final int BAR_HEIGHT = 60;
    private static final int TEXT_HEIGHT = 22;

    public static String code128(String text) {
        String raw = Barcode128.getRawText(text, false);
        byte[] widths = Barcode128.getBarsCode128Raw(raw);
        int total = 0;
        for (byte w : widths) {
            total += w;
        }
        int width = total + QUIET * 2;
        int height = BAR_HEIGHT + TEXT_HEIGHT;
        StringBuilder sb = new StringBuilder(2048);
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ").append(width).append(' ').append(height)
                .append("\" width=\"").append(width * 2).append("\" height=\"").append(height * 2)
                .append("\" role=\"img\" aria-label=\"條碼 ").append(escape(text)).append("\">");
        sb.append("<rect width=\"100%\" height=\"100%\" fill=\"#fff\"/>");
        int x = QUIET;
        boolean bar = true;
        for (byte w : widths) {
            if (bar) {
                sb.append("<rect x=\"").append(x).append("\" y=\"4\" width=\"").append(w).append("\" height=\"")
                        .append(BAR_HEIGHT - 4).append("\" fill=\"#000\"/>");
            }
            x += w;
            bar = !bar;
        }
        sb.append("<text x=\"").append(width / 2.0).append("\" y=\"").append(BAR_HEIGHT + 15)
                .append("\" text-anchor=\"middle\" font-family=\"ui-monospace,Menlo,Consolas,monospace\" ")
                .append("font-size=\"13\" letter-spacing=\"1.5\" fill=\"#111\">").append(escape(text))
                .append("</text></svg>");
        return sb.toString();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
