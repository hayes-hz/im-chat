package common;

import java.util.ArrayList;
import java.util.List;

/**
 * 聊天记录分页计算（纯函数，不碰数据库）。
 * <p>
 * 分页看起来简单，实际有两个常见坑：
 * <ol>
 *   <li><b>页码从 0 还是 1 开始</b>：这里统一用 <b>1 起始</b>（界面显示「第 1 页」符合直觉），
 *       越界页码会被夹到合法区间，不会算出负数偏移量；</li>
 *   <li><b>偏移量溢出</b>：{@code (page-1)*pageSize} 在 int 上很容易溢出，
 *       分页参数又直接来自用户输入，所以先夹取页码再算，最后以 long 计算并夹回 int。</li>
 * </ol>
 * 把这段逻辑独立成类，就能在 {@code SelfTest} 里不连数据库、不起服务端直接验证边界值。
 */
public final class Pager {

    /** 默认每页条数 */
    public static final int DEFAULT_PAGE_SIZE = 20;

    private Pager() {
    }

    /** 每页条数下限，防止 {@code pageSize=0} 造成除零 */
    public static int normalizePageSize(int pageSize) {
        return pageSize <= 0 ? DEFAULT_PAGE_SIZE : pageSize;
    }

    /** 把页码夹到 {@code [1, totalPages]}；列表为空时夹到 1（保证「第 1 页 / 共 0 页」可显示） */
    public static int clampPage(int page, int pageSize, long total) {
        int pages = totalPages(total, pageSize);
        if (pages == 0) {
            return 1;
        }
        if (page < 1) {
            return 1;
        }
        return Math.min(page, pages);
    }

    /** SQL 的 OFFSET：第 1 页偏移 0，第 2 页偏移 pageSize */
    public static int offset(int page, int pageSize) {
        int size = normalizePageSize(pageSize);
        int safePage = Math.max(page, 1);
        long offset = (long) (safePage - 1) * size;
        return (int) Math.min(offset, Integer.MAX_VALUE);
    }

    /** 总页数：向上取整；无数据时为 0 页 */
    public static int totalPages(long total, int pageSize) {
        int size = normalizePageSize(pageSize);
        if (total <= 0) {
            return 0;
        }
        return (int) ((total + size - 1) / size);
    }

    /** 是否还有下一页 */
    public static boolean hasNext(int page, int pageSize, long total) {
        return page < totalPages(total, pageSize);
    }

    /** 是否还有上一页 */
    public static boolean hasPrevious(int page) {
        return page > 1;
    }

    /** 本页实际条数（末页可能不满） */
    public static int sizeOfPage(int page, int pageSize, long total) {
        int pages = totalPages(total, pageSize);
        int safePage = Math.max(page, 1);
        if (pages == 0 || safePage > pages) {
            return 0;
        }
        int size = normalizePageSize(pageSize);
        if (safePage < pages) {
            return size;
        }
        return (int) (total - (long) (pages - 1) * size);
    }

    /**
     * 对已有列表做内存分页，供自测与「已经全查出来」的场景使用。
     * 页码越界时返回空列表而不是抛异常，界面直接展示「本页无数据」即可。
     */
    public static <T> List<T> slice(List<T> source, int page, int pageSize) {
        List<T> result = new ArrayList<>();
        if (source == null || source.isEmpty()) {
            return result;
        }
        int size = normalizePageSize(pageSize);
        int safePage = Math.max(page, 1);
        int from = offset(safePage, size);
        if (from >= source.size()) {
            return result;
        }
        int to = Math.min(from + size, source.size());
        return new ArrayList<>(source.subList(from, to));
    }
}
