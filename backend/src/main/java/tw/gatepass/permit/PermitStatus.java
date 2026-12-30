package tw.gatepass.permit;

/**
 * 放行單狀態（需求規格書 5.4）。
 * 「草稿」不在此列：草稿另存於 drafts 資料表，尚未成為正式單據，也不佔用單號（FR-01：草稿不等於送審）。
 */
public enum PermitStatus {
    PENDING("待簽核"),
    APPROVED("已核准"),
    RETURNED("退回"),
    EXITED("已出廠"),
    CANCELLED("撤回／作廢"),
    EXPIRED("逾期失效");

    private final String label;

    PermitStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
