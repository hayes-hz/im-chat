package common;

import java.util.Map;

/**
 * 扁平文本编解码：把 {@code Map<String,String>} 与一行字符串互相转换。
 * <p>
 * <b>为什么不用 JSON？</b>
 * 课程约定「编译期不依赖任何第三方 jar」，手写 JSON 解析器要处理嵌套、数组、数字、
 * 转义等一大堆语法，属于典型的杀鸡用牛刀。IM 的每个协议帧都是一层扁平字段
 * （昵称、内容、群号……），用 {@code key=value} 拼接完全够用，而且抓包时肉眼可读。
 * <p>
 * <b>转义是必需的</b>：字段值里天然会出现 {@code =}（例如「1+1=2」）与 {@code &}
 * （例如链接里的查询串），如果直接拼进去，解析时就会把一条字段切成两条。
 * 因此定义四个转义序列，转义字符是反斜杠：
 * <pre>
 *   \\  ->  \\\\   反斜杠本身
 *   \n  ->  \\n    换行（聊天内容是多行文本，必须能安全承载）
 *   \r  ->  \\r    回车
 *   =   ->  \\e    等号
 *   &amp;   ->  \\a    与号
 * </pre>
 * 转义时先处理反斜杠再处理其它字符，保证不会出现二次转义；
 * 反转义时按「遇到反斜杠就看下一个字符」的单遍扫描实现，天然不会误判。
 */
public final class Codec {

    private static final char ESCAPE = '\\';

    private Codec() {
    }

    /** 键值表 → 文本；空表返回空串 */
    public static String encode(Map<String, String> fields) {
        if (fields == null || fields.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            if (builder.length() > 0) {
                builder.append('&');
            }
            builder.append(escape(entry.getKey())).append('=').append(escape(entry.getValue()));
        }
        return builder.toString();
    }

    /**
     * 文本 → 键值表。
     * <p>
     * 用 {@code split("&", -1)} 保留末尾空字段；没有 {@code =} 的片段直接跳过，
     * 这样对畸形输入是「尽力解析」而不是抛异常——网络对端可能被手工构造过。
     */
    public static java.util.Map<String, String> decode(String text) {
        java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
        if (text == null || text.isEmpty()) {
            return map;
        }
        for (String pair : text.split("&", -1)) {
            int index = pair.indexOf('=');
            if (index < 0) {
                continue;
            }
            map.put(unescape(pair.substring(0, index)), unescape(pair.substring(index + 1)));
        }
        return map;
    }

    /** 转义：单遍扫描，先判反斜杠，再判其它保留字符 */
    public static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case ESCAPE -> builder.append(ESCAPE).append(ESCAPE);
                case '\n' -> builder.append(ESCAPE).append('n');
                case '\r' -> builder.append(ESCAPE).append('r');
                case '=' -> builder.append(ESCAPE).append('e');
                case '&' -> builder.append(ESCAPE).append('a');
                default -> builder.append(ch);
            }
        }
        return builder.toString();
    }

    /** 反转义：遇到反斜杠就消费下一个字符，未知转义序列原样保留（宽容策略） */
    public static String unescape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch != ESCAPE || i + 1 >= value.length()) {
                builder.append(ch);
                continue;
            }
            char next = value.charAt(++i);
            switch (next) {
                case ESCAPE -> builder.append(ESCAPE);
                case 'n' -> builder.append('\n');
                case 'r' -> builder.append('\r');
                case 'e' -> builder.append('=');
                case 'a' -> builder.append('&');
                default -> builder.append(ESCAPE).append(next);
            }
        }
        return builder.toString();
    }

    // ------------------------------------------------------------------ 读取辅助

    public static String get(Map<String, String> fields, String key, String defaultValue) {
        String value = fields.get(key);
        return value == null ? defaultValue : value;
    }

    public static int getInt(Map<String, String> fields, String key, int defaultValue) {
        try {
            return Integer.parseInt(get(fields, key, "").trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static long getLong(Map<String, String> fields, String key, long defaultValue) {
        try {
            return Long.parseLong(get(fields, key, "").trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static boolean getBool(Map<String, String> fields, String key, boolean defaultValue) {
        String value = fields.get(key);
        if (value == null) {
            return defaultValue;
        }
        return "1".equals(value) || "true".equalsIgnoreCase(value) || "Y".equalsIgnoreCase(value);
    }

    /** 布尔 → 文本，统一用 "1"/"0"，避免 true/false 大小写歧义 */
    public static String bool(boolean value) {
        return value ? "1" : "0";
    }
}
