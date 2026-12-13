package common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 文件传输记录，对应 {@code tb_file_transfer} 一行。
 * <p>
 * <b>为什么接收端要记录 {@code savedPath}？</b>
 * 传文件最容易出的事故是「收到了但不知道存哪了」。把落盘绝对路径写进记录，
 * 界面上就能提供「打开所在文件夹」，排查问题时也能直接确认文件是否真的写成功。
 * <p>
 * 文件内容本身<b>不进数据库</b>：数据库存大二进制会迅速膨胀且备份困难。
 * 正文通过协议帧传输（Base64 承载），落盘到接收目录，数据库只留元数据。
 */
public record FileTransfer(long id,
                           String fromUser,
                           String toUser,
                           String fileName,
                           long fileSize,
                           String savedPath,
                           String createdAt) {

    /** 人类可读的大小，界面上直接展示 */
    public String readableSize() {
        if (fileSize < 1024) {
            return fileSize + " B";
        }
        if (fileSize < 1024 * 1024) {
            return String.format("%.1f KB", fileSize / 1024.0);
        }
        return String.format("%.2f MB", fileSize / (1024.0 * 1024));
    }

    public Map<String, String> toFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id", String.valueOf(id));
        fields.put("from", fromUser == null ? "" : fromUser);
        fields.put("to", toUser == null ? "" : toUser);
        fields.put("fileName", fileName == null ? "" : fileName);
        fields.put("fileSize", String.valueOf(fileSize));
        fields.put("savedPath", savedPath == null ? "" : savedPath);
        fields.put("time", createdAt == null ? "" : createdAt);
        return fields;
    }

    public static FileTransfer fromFields(Map<String, String> fields) {
        return new FileTransfer(
                Codec.getLong(fields, "id", 0),
                Codec.get(fields, "from", ""),
                Codec.get(fields, "to", ""),
                Codec.get(fields, "fileName", ""),
                Codec.getLong(fields, "fileSize", 0),
                Codec.get(fields, "savedPath", ""),
                Codec.get(fields, "time", ""));
    }
}
