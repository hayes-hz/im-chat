package common;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 时间工具：统一「时间在数据库、协议、界面」三处之间的字符串形态。
 * <p>
 * <b>为什么统一成 {@code yyyy-MM-dd HH:mm:ss} 字符串？</b>
 * 这个格式有两个好用性质：
 * <ol>
 *   <li><b>字典序即时间序</b>——按字符串排序得到的顺序与按时间排序一致，
 *       于是「时间范围查询」不必解析成对象，直接比字符串即可，分页排序也不会出错；</li>
 *   <li><b>肉眼可读且无时区歧义</b>——抓包与直接看库时不用换算。</li>
 * </ol>
 * 因此时间字段在协议里就是普通字符串，只有落库时由 JDBC 的 {@code Timestamp} 做一次转换。
 */
public final class TimeUtil {

    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private TimeUtil() {
    }

    /** 当前时间，落库与协议统一使用 */
    public static String now() {
        return LocalDateTime.now().format(FULL);
    }

    public static String today() {
        return LocalDate.now().format(DAY);
    }

    public static String format(LocalDateTime time) {
        return time == null ? "" : time.format(FULL);
    }

    public static String format(Timestamp timestamp) {
        return timestamp == null ? "" : timestamp.toLocalDateTime().format(FULL);
    }

    public static String format(java.util.Date date) {
        return date == null ? "" : format(new Timestamp(date.getTime()));
    }

    /** 解析失败返回 null，让调用方决定是「忽略该条件」还是「报错」 */
    public static LocalDateTime parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(normalize(text), FULL);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 把用户输入的时间补全成完整格式：只填日期时补 00:00:00，
     * 这样界面上「起始日期 / 结束日期」两个日历框就够用了。
     */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        if (trimmed.length() == 10) {
            return trimmed + " 00:00:00";
        }
        if (trimmed.length() == 16) {
            return trimmed + ":00";
        }
        return trimmed;
    }

    /**
     * 判断时间是否落在 [{@code from}, {@code to}] 区间内。
     * <p>
     * 两个边界都允许为空（表示不限）。结束边界只给到日期时自动补到当日 23:59:59，
     * 否则「查到 2026-09-10」会把当天 09:00 的消息漏掉——这是时间范围查询最常见的 off-by-one。
     */
    public static boolean inRange(String time, String from, String to) {
        if (time == null || time.isEmpty()) {
            return true;
        }
        if (from != null && !from.isBlank() && time.compareTo(normalize(from)) < 0) {
            return false;
        }
        if (to != null && !to.isBlank()) {
            String upper = to.trim();
            if (upper.length() == 10) {
                upper = upper + " 23:59:59";
            } else {
                upper = normalize(upper);
            }
            if (time.compareTo(upper) > 0) {
                return false;
            }
        }
        return true;
    }

    /** 只取日期部分（界面按天分组显示历史记录用） */
    public static String dayOf(String time) {
        if (time == null || time.length() < 10) {
            return time == null ? "" : time;
        }
        return time.substring(0, 10);
    }

    /** 只取时分（聊天消息行首显示时间用） */
    public static String timeOf(String time) {
        if (time == null || time.length() < 16) {
            return time == null ? "" : time;
        }
        return time.substring(11, 16);
    }

    /** 是否为空白（服务端判空统一入口，避免各处重复写 null/trim 判断） */
    public static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
