package tw.gatepass.common;

import java.util.List;

/** 分頁查詢結果。page 從 1 起算。 */
public record PageResult<T>(List<T> items, long total, int page, int size) {

    public static int clampSize(Integer size) {
        if (size == null || size < 1) {
            return 20;
        }
        return Math.min(size, 100);
    }

    public static int clampPage(Integer page) {
        return page == null || page < 1 ? 1 : page;
    }
}
