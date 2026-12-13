package server.net;

import common.FileTransfer;
import server.db.FileDao;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;

/**
 * 文件传输处理器：负责把收到的二进制内容落盘，并登记传输记录。
 * <p>
 * <b>为什么不把文件切成分块？</b>
 * 课程场景下文件（图片、文档）通常在几 MB 以内，而协议单帧上限是 8MB，
 * 一帧承载 + Base64 编码已经够用，实现与调试成本最低。
 * 分块传输的复杂度主要在两处：接收端要维护「半文件」状态、断线后要做续传校验，
 * 收益在局域网内并不明显。这是有意的取舍，报告中会说明「大文件应改为分块」的改进方向。
 * <p>
 * <b>Base64 会让体积涨 33%</b>，所以本类设了双重上限：
 * 编码前先看客户端声明的 {@code fileSize}，解码后还要按实际字节数再验一次——
 * 客户端申报的大小不可信，真正的防线是解码后的实际长度。
 * <p>
 * <b>文件名必须清洗</b>：{@code ../../windows/system32/x.txt} 这类路径如果直接拼接，
 * 就会把文件写到目录之外（路径穿越）。{@link #sanitizeFileName} 只保留文件名部分并过滤特殊字符，
 * 落盘时再统一加时间戳前缀，既防覆盖也防穿越。
 */
public final class FileTransferHandler {

    /** 单文件大小上限 4MB（Base64 后约 5.4MB，仍在 8MB 单帧上限之内） */
    public static final long MAX_FILE_BYTES = 4L * 1024 * 1024;

    /** 服务端留存副本的目录 */
    private static final String SERVER_DIR = "server_files";

    private final FileDao fileDao = new FileDao();

    /**
     * 解码并保存文件。
     *
     * @param fromUser    发送者
     * @param toUser      接收者
     * @param fileName    原始文件名（会被清洗）
     * @param base64Data  Base64 编码的文件内容
     * @param declaredSize 客户端申报的大小，用于提前拒绝超大文件
     * @return 落盘后的绝对路径；校验失败或写盘失败返回空串
     */
    public String save(String fromUser, String toUser, String fileName, String base64Data, long declaredSize) {
        if (declaredSize > MAX_FILE_BYTES) {
            System.out.println("[文件] 拒绝超大文件：" + declaredSize + " 字节");
            return "";
        }
        byte[] data;
        try {
            data = Base64.getDecoder().decode(base64Data == null ? "" : base64Data);
        } catch (IllegalArgumentException e) {
            System.out.println("[文件] Base64 解码失败：" + e.getMessage());
            return "";
        }
        if (data.length > MAX_FILE_BYTES) {
            System.out.println("[文件] 解码后超出上限，已丢弃：" + data.length + " 字节");
            return "";
        }
        String safeName = sanitizeFileName(fileName);
        try {
            Path directory = Paths.get(SERVER_DIR, "to_" + sanitizeFileName(toUser)).toAbsolutePath();
            Files.createDirectories(directory);
            Path target = directory.resolve(System.currentTimeMillis() + "_" + safeName);
            try (OutputStream out = Files.newOutputStream(target)) {
                out.write(data);
            }
            FileTransfer record = fileDao.insert(new FileTransfer(0, fromUser, toUser, safeName,
                    data.length, target.toString(), ""));
            System.out.println("[文件] 已保存 " + target + "（" + data.length + " 字节）"
                    + (record == null ? "，记录未落库" : "，记录 id=" + record.id()));
            return target.toString();
        } catch (IOException e) {
            System.out.println("[文件] 写盘失败：" + e.getMessage());
            return "";
        }
    }

    /**
     * 清洗文件名：委托给 {@link common.FileNames#sanitizeFileName}。
     * <p>
     * 保留这个转发方法是为了让「文件传输」相关逻辑在本类里自成一体，
     * 同时保证服务端与客户端用的是<b>同一份</b>清洗实现（不可能出现一边防住、一边漏掉）。
     */
    public static String sanitizeFileName(String fileName) {
        return common.FileNames.sanitizeFileName(fileName);
    }

    /** 人类可读的大小，日志与界面共用 */
    public static String readableSize(long bytes) {
        return common.FileNames.readableSize(bytes);
    }
}
