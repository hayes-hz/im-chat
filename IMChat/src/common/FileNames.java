package common;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;

/**
 * 文件名与文件落盘的公共工具（服务端与客户端共用）。
 * <p>
 * <b>为什么放在 common？</b>
 * 服务端要把收到的文件存成副本，客户端要把推送来的文件存到本地下载目录，
 * 两边都要做「清洗文件名 + 防覆盖 + 可读大小」这三件完全一样的事。
 * 放在 common 里两边复用，避免出现「服务端防了路径穿越、客户端忘了防」的不一致。
 * <p>
 * <b>路径穿越是什么？</b>
 * 如果对端发来文件名 {@code ..\..\..\windows\system32\x.txt}，而接收方直接
 * {@code directory.resolve(fileName)}，文件就会被写到目录之外，覆盖系统文件。
 * 这是文件传输功能里最典型的安全漏洞，所以必须先 {@link #sanitizeFileName} 再落盘。
 */
public final class FileNames {

    private FileNames() {
    }

    /**
     * 清洗文件名：只取最后一段路径、替换各平台的非法字符、限制长度。
     * 传入 {@code ../../etc/passwd} 只会得到 {@code passwd}。
     */
    public static String sanitizeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "unnamed";
        }
        String name = fileName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return "unnamed";
        }
        return name.length() > 80 ? name.substring(0, 80) : name;
    }

    /**
     * 把 Base64 文本解码并写入目录，返回落盘路径。
     * <p>
     * 落盘文件名统一加时间戳前缀：同名文件反复接收时不会互相覆盖，
     * 也便于按时间在文件管理器里排序。
     *
     * @return 绝对路径；解码或写盘失败返回空串
     */
    public static String saveBase64(String directory, String fileName, String base64Data) {
        byte[] data;
        try {
            data = Base64.getDecoder().decode(base64Data == null ? "" : base64Data);
        } catch (IllegalArgumentException e) {
            return "";
        }
        return saveBytes(directory, fileName, data);
    }

    /** 把字节数组写入目录，返回绝对路径；失败返回空串 */
    public static String saveBytes(String directory, String fileName, byte[] data) {
        try {
            Path dir = Paths.get(directory).toAbsolutePath();
            Files.createDirectories(dir);
            Path target = dir.resolve(System.currentTimeMillis() + "_" + sanitizeFileName(fileName));
            try (OutputStream out = Files.newOutputStream(target)) {
                out.write(data == null ? new byte[0] : data);
            }
            return target.toString();
        } catch (IOException e) {
            return "";
        }
    }

    /** 字节数组 → Base64 文本 */
    public static String toBase64(byte[] data) {
        return Base64.getEncoder().encodeToString(data == null ? new byte[0] : data);
    }

    /** 人类可读的大小 */
    public static String readableSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.2f MB", bytes / (1024.0 * 1024));
    }

    /** 按扩展名粗略判断是否为可在界面内预览的图片 */
    public static boolean isImage(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase();
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".gif") || lower.endsWith(".bmp");
    }

    /** 取扩展名（含点），没有扩展名时返回空串 */
    public static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot).toLowerCase();
    }
}
