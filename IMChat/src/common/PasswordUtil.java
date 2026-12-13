package common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 口令摘要工具。
 * <p>
 * <b>为什么不直接存明文？</b>
 * 数据库一旦被导出（备份文件、误提交、旁路读取），明文口令就是直接可用的账号。
 * 课程设计虽小，但「口令字段永不存明文」是必须固化的习惯。
 * <p>
 * <b>为什么用 SHA-256 而不是 MD5？</b>
 * MD5 已有高效碰撞构造，且长度只有 128 位；SHA-256 由 JDK 自带
 * （{@code MessageDigest}），零依赖且工程上完全够用于教学场景。
 * 生产环境应改用 bcrypt/PBKDF2 这类加盐慢哈希——加盐可以抵御彩虹表，
 * 慢哈希可以抬高离线爆破成本，这两点会在报告的「安全取舍」里说明。
 * <p>
 * 摘要结果统一转成<b>小写十六进制</b>，保证同一口令在任何平台、任何 JDK 上
 * 得到的字符串完全一致（用 {@code Arrays.toString(byte[])} 会带上方括号与逗号，
 * 无法直接写进 SQL，是常见错误）。
 */
public final class PasswordUtil {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private PasswordUtil() {
    }

    /** 计算 SHA-256 十六进制摘要；入参为 null 时按空串处理，保证永不返回 null */
    public static String sha256Hex(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest((raw == null ? "" : raw).getBytes(StandardCharsets.UTF_8));
            return toHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 规范强制实现的算法，走不到这里；真要发生也只能是环境损坏
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", e);
        }
    }

    /** 校验明文口令（常量时间比较，避免用长度差异泄漏信息） */
    public static boolean matches(String raw, String expectedHash) {
        String actual = sha256Hex(raw);
        if (expectedHash == null) {
            return false;
        }
        byte[] a = actual.getBytes(StandardCharsets.UTF_8);
        byte[] b = expectedHash.toLowerCase().getBytes(StandardCharsets.UTF_8);
        if (a.length != b.length) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < a.length; i++) {
            diff |= a[i] ^ b[i];
        }
        return diff == 0;
    }

    /** 口令强度校验：至少 6 位，供注册时提示用 */
    public static boolean isWeak(String raw) {
        return raw == null || raw.trim().length() < 6;
    }

    private static String toHex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            chars[i * 2] = HEX[(bytes[i] >> 4) & 0x0F];
            chars[i * 2 + 1] = HEX[bytes[i] & 0x0F];
        }
        return new String(chars);
    }
}
