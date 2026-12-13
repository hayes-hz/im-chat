package server.db;

import common.FileTransfer;
import common.TimeUtil;
import db.DatabaseManager;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 文件传输记录 DAO。
 * <p>
 * 只存元数据（文件名、大小、落盘路径），<b>不存文件本体</b>：
 * 把几 MB 的二进制塞进数据库会让备份体积与恢复时间迅速失控，
 * 而文件系统本来就是干这个的。这条边界划清后，「文件传输」与「消息记录」
 * 两个功能的存储压力互不干扰。
 */
public final class FileDao {

    private final DatabaseManager db = DatabaseManager.getInstance();
    private final MemoryStore memory = MemoryStore.getInstance();

    /**
     * 查询字段列表。
     * <p>
     * 以空格开头、以换行结尾，理由与 {@code MessageDao.COLUMNS} 相同：
     * 文本块会去掉行尾空格、且开界符后的换行不进内容，
     * 一前一后两个「隐形字符」缺一个都会拼出语法错误的 SQL。
     */
    private static final String COLUMNS =
            " id, from_user, to_user, file_name, file_size, saved_path, created_at\n";

    public FileTransfer insert(FileTransfer transfer) {
        if (transfer == null) {
            return null;
        }
        String createdAt = TimeUtil.isBlank(transfer.createdAt()) ? TimeUtil.now() : transfer.createdAt();
        if (!db.isAvailable()) {
            return memory.insertFile(transfer);
        }
        return db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO tb_file_transfer
                        (from_user, to_user, file_name, file_size, saved_path, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS)) {
                statement.setString(1, transfer.fromUser());
                statement.setString(2, transfer.toUser());
                statement.setString(3, transfer.fileName());
                statement.setLong(4, transfer.fileSize());
                statement.setString(5, transfer.savedPath());
                statement.setString(6, createdAt);
                if (statement.executeUpdate() == 0) {
                    return null;
                }
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    long id = keys.next() ? keys.getLong(1) : 0;
                    return new FileTransfer(id, transfer.fromUser(), transfer.toUser(),
                            transfer.fileName(), transfer.fileSize(), transfer.savedPath(), createdAt);
                }
            }
        }, null);
    }

    /** 与某人相关的传输记录（收发双向），新记录在前 */
    public List<FileTransfer> listByUser(String username, int limit) {
        if (!db.isAvailable()) {
            return memory.filesOf(username, limit);
        }
        List<FileTransfer> result = db.withConnection(connection -> {
            List<FileTransfer> transfers = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT """ + COLUMNS + """
                    FROM tb_file_transfer
                    WHERE from_user = ? OR to_user = ?
                    ORDER BY created_at DESC, id DESC
                    LIMIT ?
                    """)) {
                statement.setString(1, username);
                statement.setString(2, username);
                statement.setInt(3, limit);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        transfers.add(read(rs));
                    }
                }
            }
            return transfers;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    public int count() {
        if (!db.isAvailable()) {
            return 0;
        }
        Integer count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM tb_file_transfer");
                 ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }, 0);
        return count == null ? 0 : count;
    }

    private static FileTransfer read(ResultSet rs) throws SQLException {
        return new FileTransfer(
                DbUtil.lng(rs, "id"),
                DbUtil.str(rs, "from_user"),
                DbUtil.str(rs, "to_user"),
                DbUtil.str(rs, "file_name"),
                DbUtil.lng(rs, "file_size"),
                DbUtil.str(rs, "saved_path"),
                DbUtil.time(rs, "created_at"));
    }
}
