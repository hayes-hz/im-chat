package common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 在线状态常量。
 * <p>
 * 用集中定义的字符串常量而不是 int，是因为状态要直接落库（{@code tb_user.status}）
 * 也要在协议里传输，字符串在抓包和直接查库时自解释，省掉一张对照表。
 */
public final class UserStatus {

    public static final String ONLINE = "ONLINE";
    public static final String OFFLINE = "OFFLINE";
    public static final String BUSY = "BUSY";
    public static final String INVISIBLE = "INVISIBLE";

    /** 界面上可选的四个状态，顺序即下拉框顺序 */
    public static final String[] SELECTABLE = {ONLINE, BUSY, INVISIBLE, OFFLINE};

    private UserStatus() {
    }

    /** 只有 ONLINE 与 BUSY 会被别人看到「在线」；隐身与离线对外都表现为不可见 */
    public static boolean visibleAsOnline(String status) {
        return ONLINE.equals(status) || BUSY.equals(status);
    }

    public static String labelOf(String status) {
        return switch (status == null ? "" : status) {
            case ONLINE -> "在线";
            case BUSY -> "忙碌";
            case INVISIBLE -> "隐身";
            case OFFLINE -> "离线";
            default -> status == null || status.isEmpty() ? "未知" : status;
        };
    }

    /** 供界面下拉框构造「码 → 中文」映射 */
    public static Map<String, String> options() {
        Map<String, String> options = new LinkedHashMap<>();
        for (String status : SELECTABLE) {
            options.put(status, labelOf(status));
        }
        return options;
    }
}
