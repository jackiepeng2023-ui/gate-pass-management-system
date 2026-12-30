package tw.gatepass.settings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tw.gatepass.common.ApiException;

/**
 * 可由管理員在畫面調整的業務規則。
 * 需求規格書第 11 章列為「待確認」的規則都放在這裡並給預設值，客戶確認後不必改程式。
 */
@Service
public class SettingsService {

    public enum Type { TEXT, INT, BOOL, LIST }

    /** 清單型設定的分隔符號：頓號、逗號、分號或換行都接受，儲存時統一為頓號。 */
    private static final Pattern LIST_SEPARATOR = Pattern.compile("[、,，;；\\n\\r]+");
    private static final int LIST_ITEM_MAX_LENGTH = 20;

    public record Definition(String key, String label, String help, Type type, String defaultValue, int min, int max) {}

    public record Entry(String key, String label, String help, String type, String value, String defaultValue) {}

    public static final String COMPANY_NAME = "company.name";
    public static final String PERMIT_PREFIX = "permit.prefix";
    public static final String PAPER_PREFIX = "paper.prefix";
    public static final String SEQ_DIGITS = "permit.seqDigits";
    public static final String VALIDITY_DAYS = "permit.validityDays";
    public static final String RESUBMIT_EXPIRED = "permit.allowResubmitExpired";
    public static final String MAX_EXPECTED_DAYS = "permit.maxExpectedDays";
    public static final String PAPER_DEADLINE_DAYS = "paper.backfillDeadlineDays";
    public static final String NOTIFY_EVENTS = "notify.events";
    public static final String PERMIT_UNITS = "permit.units";
    public static final String PERMIT_PURPOSES = "permit.purposes";

    private static final List<Definition> DEFINITIONS = List.of(
            new Definition(COMPANY_NAME, "公司名稱", "顯示於登入頁、放行單 PDF 與通知信", Type.TEXT, "示範股份有限公司", 1, 60),
            new Definition(PERMIT_PREFIX, "放行單單號字首", "單號＝字首＋西元年月日＋當日流水號，例如 ER202612290001",
                    Type.TEXT, "ER", 1, 6),
            new Definition(PAPER_PREFIX, "紙本補登單號字首", "紙本補登單的系統單號字首", Type.TEXT, "PB", 1, 6),
            new Definition(SEQ_DIGITS, "流水號位數", "當日流水號的最少位數，超過時自動進位", Type.INT, "4", 3, 7),
            new Definition(VALIDITY_DAYS, "核准後有效日曆天數",
                    "核准當日不計，往後第 N 個日曆天結束（23:59:59）前未出廠即失效（FR-08）", Type.INT, "3", 1, 30),
            new Definition(RESUBMIT_EXPIRED, "逾期失效後可沿用原單重送", "開啟時，經辦可修改失效的放行單並重新送審（單號不變）",
                    Type.BOOL, "true", 0, 0),
            new Definition(MAX_EXPECTED_DAYS, "預計出廠日期最多可填幾天後", "避免填入不合理的日期", Type.INT, "30", 1, 365),
            new Definition(PAPER_DEADLINE_DAYS, "紙本補登時限（天）", "出廠日期超過此天數才補登時，必須填寫逾期補登原因",
                    Type.INT, "7", 1, 90),
            new Definition(PERMIT_UNITS, "貨品單位", "填單時可選的單位，以頓號「、」分隔。只影響之後送出的單據",
                    Type.LIST, "台、件、個、箱、組、張、包、卷、支、條、片、盒、袋、桶、套、批、棧板、公斤、公噸、公尺、式", 1, 60),
            new Definition(PERMIT_PURPOSES, "事由選項", "填單時建議的事由，以頓號「、」分隔；經辦仍可自行輸入其他事由",
                    Type.LIST, "出貨、送修、借用／展示、退貨、報廢、樣品、其他", 1, 30),
            new Definition(NOTIFY_EVENTS, "簽核事件寄信通知", "送審時通知核准主管；核准、退回、失效時通知經辦", Type.BOOL, "true", 0, 0));

    private static final long CACHE_MILLIS = 15_000;

    private final JdbcClient jdbc;
    private volatile Map<String, String> cache = Map.of();
    private volatile long loadedAt = 0;

    public SettingsService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private Map<String, String> values() {
        long now = System.currentTimeMillis();
        if (now - loadedAt > CACHE_MILLIS) {
            Map<String, String> fresh = new LinkedHashMap<>();
            jdbc.sql("SELECT key, value FROM app_settings").query(rs -> {
                fresh.put(rs.getString(1), rs.getString(2));
            });
            cache = Map.copyOf(fresh);
            loadedAt = now;
        }
        return cache;
    }

    private static Definition def(String key) {
        return DEFINITIONS.stream().filter(d -> d.key().equals(key)).findFirst()
                .orElseThrow(() -> ApiException.badRequest("未知的設定項目：" + key));
    }

    public String text(String key) {
        return values().getOrDefault(key, def(key).defaultValue());
    }

    public int number(String key) {
        return Integer.parseInt(text(key));
    }

    public boolean flag(String key) {
        return Boolean.parseBoolean(text(key));
    }

    /** 清單型設定（貨品單位、事由選項）。 */
    public List<String> items(String key) {
        return splitList(text(key));
    }

    private static List<String> splitList(String value) {
        List<String> out = new ArrayList<>();
        for (String part : LIST_SEPARATOR.split(value == null ? "" : value)) {
            String item = part.strip();
            if (!item.isEmpty() && !out.contains(item)) {
                out.add(item);
            }
        }
        return out;
    }

    public List<Entry> list() {
        List<Entry> out = new ArrayList<>();
        for (Definition d : DEFINITIONS) {
            out.add(new Entry(d.key(), d.label(), d.help(), d.type().name(), text(d.key()), d.defaultValue()));
        }
        return out;
    }

    /** 更新設定並回傳實際變更的項目（舊值 → 新值），供稽核紀錄使用。 */
    @Transactional
    public Map<String, String> update(Map<String, String> changes, String updatedBy) {
        Map<String, String> changed = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : changes.entrySet()) {
            Definition d = def(e.getKey());
            String value = e.getValue() == null ? "" : e.getValue().trim();
            switch (d.type()) {
                case INT -> {
                    int n;
                    try {
                        n = Integer.parseInt(value);
                    } catch (NumberFormatException ex) {
                        throw ApiException.field(d.key(), d.label() + " 必須是整數");
                    }
                    if (n < d.min() || n > d.max()) {
                        throw ApiException.field(d.key(), d.label() + " 必須介於 " + d.min() + " 到 " + d.max());
                    }
                    value = Integer.toString(n);
                }
                case BOOL -> {
                    if (!value.equals("true") && !value.equals("false")) {
                        throw ApiException.field(d.key(), d.label() + " 必須是 true 或 false");
                    }
                }
                case LIST -> {
                    List<String> items = splitList(value);
                    if (items.size() < d.min() || items.size() > d.max()) {
                        throw ApiException.field(d.key(), d.label() + " 必須有 " + d.min() + " 到 " + d.max() + " 個項目");
                    }
                    for (String item : items) {
                        if (item.length() > LIST_ITEM_MAX_LENGTH) {
                            throw ApiException.field(d.key(),
                                    d.label() + " 的每個項目最多 " + LIST_ITEM_MAX_LENGTH + " 個字：「" + item + "」過長");
                        }
                    }
                    value = String.join("、", items);
                    if (value.length() > 500) {
                        throw ApiException.field(d.key(), d.label() + " 的總長度過長，請減少項目");
                    }
                }
                case TEXT -> {
                    if (value.length() < d.min() || value.length() > d.max()) {
                        throw ApiException.field(d.key(), d.label() + " 長度必須介於 " + d.min() + " 到 " + d.max() + " 個字");
                    }
                    if ((d.key().equals(PERMIT_PREFIX) || d.key().equals(PAPER_PREFIX))
                            && !value.matches("[A-Z]{1,6}")) {
                        throw ApiException.field(d.key(), d.label() + " 只能使用大寫英文字母");
                    }
                }
            }
            String old = text(d.key());
            if (!old.equals(value)) {
                jdbc.sql("""
                        INSERT INTO app_settings (key, value, updated_by) VALUES (?, ?, ?)
                        ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_by = EXCLUDED.updated_by,
                                                        updated_at = now()
                        """).params(d.key(), value, updatedBy).update();
                changed.put(d.label(), old + " → " + value);
            }
        }
        String permit = changes.getOrDefault(PERMIT_PREFIX, text(PERMIT_PREFIX));
        String paper = changes.getOrDefault(PAPER_PREFIX, text(PAPER_PREFIX));
        if (permit != null && permit.trim().equals(paper == null ? "" : paper.trim())) {
            throw ApiException.field(PAPER_PREFIX, "紙本補登單號字首不可與放行單單號字首相同");
        }
        loadedAt = 0;
        return changed;
    }
}
