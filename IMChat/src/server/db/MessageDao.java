package server.db;

import common.Message;
import common.Pager;
import common.TimeUtil;
import db.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 消息记录 DAO：写入、分页读取、关键字检索、已读/投递标记。
 * <p>
 * <b>分页为什么用 {@code LIMIT ? OFFSET ?} 而不是「记住上一条 id」？</b>
 * 聊天记录允许按会话与时间范围任意跳页（「第 3 页」「跳到 2026-09-10」），
 * 只有偏移量语义才支持；游标分页虽然更快，但只能顺序翻。
 * 本项目数据量小（课程演示），可读性优先。
 * 偏移量的边界计算交给 {@link Pager}，避免在 SQL 里出现负 OFFSET。
 * <p>
 * <b>为什么查询结果统一「新→旧」？</b>
 * 聊天窗口默认显示最新的一页，因此存储层按 {@code created_at DESC} 返回最自然；
 * 界面展示时再反转成「旧→新」（见 {@code ChatPanel.renderHistory}）。
 * 这样「取最近一页」就是 {@code LIMIT pageSize OFFSET 0}，不需要先 COUNT 再算偏移。
 * <p>
 * <b>排序为什么要带 {@code id DESC} 兜底？</b>
 * {@code created_at} 精度是秒，同一秒内可能有多条消息；只按时间排序时它们的相对顺序
 * 由存储引擎决定，翻页时会出现「同一秒的消息在相邻两页间跳动或重复」。
 * 加上自增主键作为第二排序键，顺序就完全确定了。
 */
public final class MessageDao {

    private final DatabaseManager db = DatabaseManager.getInstance();
    private final MemoryStore memory = MemoryStore.getInstance();

    /**
     * 查询字段列表。
     * <p>
     * 这个常量以空格开头、以换行结尾，两个细节都不是随手写的：
     * <ul>
     *   <li><b>开头必须有空格</b>——文本块的「偶然空白」规则会去掉每行行尾空格，
     *       所以 {@code SELECT } 末尾的空格会被吃掉，必须在这里补回来，
     *       否则会拼出 {@code SELECTid, from_user, ...} 这种语法错误；</li>
     *   <li><b>结尾必须有换行</b>——拼接的第二段是文本块 {@code """\nFROM tb_message..."""}，
     *       文本块的<b>开界符后面紧跟的那个换行属于定界符本身、不进内容</b>，
     *       因此第二段内容是直接从 {@code FROM} 开始的。若这里不补一个换行，
     *       就会拼出 {@code ...created_atFROM tb_message}（这是最容易踩的坑，
     *       本项目的自测里专门覆盖了这条 SELECT 语句能真正执行）。</li>
     * </ul>
     */
    private static final String COLUMNS =
            " id, from_user, to_user, group_id, content, msg_type, is_delivered, is_read, created_at\n";

    /**
     * 写入一条消息。
     *
     * @return 入库后的消息（含自增 id 与规范化的时间）；失败返回 null
     */
    public Message insert(Message message) {
        if (message == null) {
            return null;
        }
        String createdAt = TimeUtil.isBlank(message.createdAt()) ? TimeUtil.now() : message.createdAt();
        if (!db.isAvailable()) {
            return memory.insertMessage(message);
        }
        return db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO tb_message
                        (from_user, to_user, group_id, content, msg_type, is_delivered, is_read, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS)) {
                statement.setString(1, message.fromUser());
                statement.setString(2, message.toUser() == null ? "" : message.toUser());
                statement.setLong(3, message.groupId());
                statement.setString(4, message.content());
                statement.setString(5, message.msgType());
                statement.setBoolean(6, message.delivered());
                statement.setBoolean(7, message.read());
                statement.setString(8, createdAt);
                if (statement.executeUpdate() == 0) {
                    return null;
                }
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    long id = keys.next() ? keys.getLong(1) : 0;
                    return new Message(id, message.fromUser(), message.toUser(), message.groupId(),
                            message.content(), message.msgType(), message.delivered(),
                            message.read(), createdAt);
                }
            }
        }, null);
    }

    /** 单聊会话分页：返回最新的一页，按「新→旧」排列 */
    public List<Message> loadConversation(String userA, String userB, int page, int pageSize) {
        if (!db.isAvailable()) {
            return memory.conversation(userA, userB, page, pageSize);
        }
        List<Message> result = db.withConnection(connection -> {
            List<Message> messages = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT """ + COLUMNS + """
                    FROM tb_message
                    WHERE group_id = 0
                      AND ((from_user = ? AND to_user = ?) OR (from_user = ? AND to_user = ?))
                    ORDER BY created_at DESC, id DESC
                    LIMIT ? OFFSET ?
                    """)) {
                statement.setString(1, userA);
                statement.setString(2, userB);
                statement.setString(3, userB);
                statement.setString(4, userA);
                statement.setInt(5, Pager.normalizePageSize(pageSize));
                statement.setInt(6, Pager.offset(page, pageSize));
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        messages.add(read(rs));
                    }
                }
            }
            return messages;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    public long countConversation(String userA, String userB) {
        if (!db.isAvailable()) {
            return memory.countConversation(userA, userB);
        }
        Long count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT COUNT(*) FROM tb_message
                    WHERE group_id = 0
                      AND ((from_user = ? AND to_user = ?) OR (from_user = ? AND to_user = ?))
                    """)) {
                statement.setString(1, userA);
                statement.setString(2, userB);
                statement.setString(3, userB);
                statement.setString(4, userA);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        }, 0L);
        return count == null ? 0L : count;
    }

    /** 群聊分页：同样返回最新的一页（新→旧） */
    public List<Message> loadGroupConversation(long groupId, int page, int pageSize) {
        if (!db.isAvailable()) {
            return memory.groupConversation(groupId, page, pageSize);
        }
        List<Message> result = db.withConnection(connection -> {
            List<Message> messages = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT """ + COLUMNS + """
                    FROM tb_message
                    WHERE group_id = ?
                    ORDER BY created_at DESC, id DESC
                    LIMIT ? OFFSET ?
                    """)) {
                statement.setLong(1, groupId);
                statement.setInt(2, Pager.normalizePageSize(pageSize));
                statement.setInt(3, Pager.offset(page, pageSize));
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        messages.add(read(rs));
                    }
                }
            }
            return messages;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    public long countGroupConversation(long groupId) {
        if (!db.isAvailable()) {
            return memory.countGroupConversation(groupId);
        }
        Long count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM tb_message WHERE group_id = ?")) {
                statement.setLong(1, groupId);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        }, 0L);
        return count == null ? 0L : count;
    }

    /**
     * 按会话 + 时间范围 + 关键字检索。
     * <p>
     * 关键字为空串时退化成「只按时间范围查」；时间边界为空串时退化成「不限该侧」。
     * 用 SQL 里的 {@code IFNULL(NULLIF(?, ''), ...)} 表达「空参即不限」，
     * 避免为四种参数组合写四段 SQL。
     */
    public List<Message> search(String userA, String userB, String keyword,
                                String from, String to, int limit) {
        if (!db.isAvailable()) {
            return memory.search(userA, userB, keyword, from, to, limit);
        }
        List<Message> result = db.withConnection(connection -> {
            List<Message> messages = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT """ + COLUMNS + """
                    FROM tb_message
                    WHERE group_id = 0
                      AND ((from_user = ? AND to_user = ?) OR (from_user = ? AND to_user = ?))
                      AND content LIKE ?
                      AND created_at >= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                      AND created_at <= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                    ORDER BY created_at DESC, id DESC
                    LIMIT ?
                    """)) {
                statement.setString(1, userA);
                statement.setString(2, userB);
                statement.setString(3, userB);
                statement.setString(4, userA);
                statement.setString(5, "%" + (keyword == null ? "" : keyword.trim()) + "%");
                statement.setString(6, lowerBound(from));
                statement.setString(7, upperBound(to));
                statement.setInt(8, limit);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        messages.add(read(rs));
                    }
                }
            }
            return messages;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    /** 全库检索：我参与的私聊（收发双向）与我所在群的消息 */
    public List<Message> searchForUser(String username, String keyword, String from, String to, int limit) {
        if (!db.isAvailable()) {
            return memory.searchForUser(username, keyword, from, to, limit);
        }
        List<Message> result = db.withConnection(connection -> {
            List<Message> messages = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT """ + COLUMNS + """
                    FROM tb_message
                    WHERE (
                            (group_id = 0 AND (from_user = ? OR to_user = ?))
                         OR group_id IN (
                                SELECT m.group_id FROM tb_group_member m
                                JOIN tb_user u ON u.id = m.user_id
                                WHERE u.username = ?)
                          )
                      AND content LIKE ?
                      AND created_at >= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                      AND created_at <= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                    ORDER BY created_at DESC, id DESC
                    LIMIT ?
                    """)) {
                statement.setString(1, username);
                statement.setString(2, username);
                statement.setString(3, username);
                statement.setString(4, "%" + (keyword == null ? "" : keyword.trim()) + "%");
                statement.setString(5, lowerBound(from));
                statement.setString(6, upperBound(to));
                statement.setInt(7, limit);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        messages.add(read(rs));
                    }
                }
            }
            return messages;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    /** 会话检索命中的总条数（与 {@link #search} 的条件保持一致，供分页器算总页数） */
    public long countSearch(String userA, String userB, String keyword, String from, String to) {
        if (!db.isAvailable()) {
            return memory.countSearch(userA, userB, keyword, from, to);
        }
        Long count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT COUNT(*)
                    FROM tb_message
                    WHERE group_id = 0
                      AND ((from_user = ? AND to_user = ?) OR (from_user = ? AND to_user = ?))
                      AND content LIKE ?
                      AND created_at >= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                      AND created_at <= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                    """)) {
                statement.setString(1, userA);
                statement.setString(2, userB);
                statement.setString(3, userB);
                statement.setString(4, userA);
                statement.setString(5, "%" + (keyword == null ? "" : keyword.trim()) + "%");
                statement.setString(6, lowerBound(from));
                statement.setString(7, upperBound(to));
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        }, 0L);
        return count == null ? 0L : count;
    }

    /** 群会话的检索分页（新→旧） */
    public List<Message> searchGroup(long groupId, String keyword, String from, String to,
                                     int page, int pageSize) {
        if (!db.isAvailable()) {
            return memory.searchGroup(groupId, keyword, from, to, page, pageSize);
        }
        List<Message> result = db.withConnection(connection -> {
            List<Message> messages = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT """ + COLUMNS + """
                    FROM tb_message
                    WHERE group_id = ?
                      AND content LIKE ?
                      AND created_at >= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                      AND created_at <= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                    ORDER BY created_at DESC, id DESC
                    LIMIT ? OFFSET ?
                    """)) {
                statement.setLong(1, groupId);
                statement.setString(2, "%" + (keyword == null ? "" : keyword.trim()) + "%");
                statement.setString(3, lowerBound(from));
                statement.setString(4, upperBound(to));
                statement.setInt(5, Pager.normalizePageSize(pageSize));
                statement.setInt(6, Pager.offset(page, pageSize));
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        messages.add(read(rs));
                    }
                }
            }
            return messages;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    public long countGroupSearch(long groupId, String keyword, String from, String to) {
        if (!db.isAvailable()) {
            return memory.countGroupSearch(groupId, keyword, from, to);
        }
        Long count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT COUNT(*)
                    FROM tb_message
                    WHERE group_id = ?
                      AND content LIKE ?
                      AND created_at >= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                      AND created_at <= STR_TO_DATE(?, '%Y-%m-%d %H:%i:%s')
                    """)) {
                statement.setLong(1, groupId);
                statement.setString(2, "%" + (keyword == null ? "" : keyword.trim()) + "%");
                statement.setString(3, lowerBound(from));
                statement.setString(4, upperBound(to));
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        }, 0L);
        return count == null ? 0L : count;
    }

    /**
     * 取出该用户全部「未投递」的私聊消息（上线补发用）。
     * <p>
     * 加 200 条上限：一次上线要补发的量必须可控，否则一个积压了很久的账号
     * 会在登录瞬间造成一大波推送，把客户端与服务端都压住。
     * 超出的部分保留 {@code is_delivered=0}，下次登录继续补发。
     */
    public List<Message> loadUndelivered(String username) {
        if (!db.isAvailable()) {
            return memory.undeliveredFor(username);
        }
        List<Message> result = db.withConnection(connection -> {
            List<Message> messages = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT """ + COLUMNS + """
                    FROM tb_message
                    WHERE group_id = 0 AND to_user = ? AND is_delivered = 0
                    ORDER BY created_at, id
                    LIMIT 200
                    """)) {
                statement.setString(1, username);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        messages.add(read(rs));
                    }
                }
            }
            return messages;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    public boolean markDelivered(long messageId) {
        if (!db.isAvailable()) {
            return memory.markDelivered(messageId);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE tb_message SET is_delivered = 1 WHERE id = ?")) {
                statement.setLong(1, messageId);
                return statement.executeUpdate() > 0;
            }
        }, Boolean.FALSE));
    }

    /** 把某人全部未投递消息标记为已投递，返回条数 */
    public int markAllDelivered(String username) {
        if (!db.isAvailable()) {
            return memory.markAllDelivered(username);
        }
        Integer count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE tb_message SET is_delivered = 1 WHERE to_user = ? AND is_delivered = 0")) {
                statement.setString(1, username);
                return statement.executeUpdate();
            }
        }, 0);
        return count == null ? 0 : count;
    }

    public boolean markRead(long messageId) {
        if (!db.isAvailable()) {
            return memory.markRead(messageId);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE tb_message SET is_read = 1, is_delivered = 1 WHERE id = ?")) {
                statement.setLong(1, messageId);
                return statement.executeUpdate() > 0;
            }
        }, Boolean.FALSE));
    }

    /**
     * 把某人的全部未读消息标记为已读（离线补发后调用）。
     * <p>
     * <b>为什么补发就要标记已读？</b>
     * 需求里写的是「上线后自动补发并标记已读」，取舍在于：
     * 离线消息补发到客户端后会立刻渲染进聊天窗口，用户打开窗口就能看到，
     * 此时保留 {@code is_read=0} 会让「未读」语义与界面表现不一致。
     * 若希望严格区分「已送达」与「已读」，应改为由客户端在真正展示后再发
     * {@code READ_ACK_REQ}（本系统已实现该通道，供实时消息使用）。
     */
    public int markAllRead(String username) {
        if (!db.isAvailable()) {
            return memory.markAllRead(username);
        }
        Integer count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE tb_message SET is_read = 1, is_delivered = 1 WHERE to_user = ? AND is_read = 0")) {
                statement.setString(1, username);
                return statement.executeUpdate();
            }
        }, 0);
        return count == null ? 0 : count;
    }

    /** 把「我收到的、来自 peer 的消息」批量标记已读，返回影响条数 */
    public int markConversationRead(String me, String peer) {        if (!db.isAvailable()) {
            return memory.markConversationRead(me, peer);
        }
        Integer count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE tb_message SET is_read = 1, is_delivered = 1
                    WHERE group_id = 0 AND to_user = ? AND from_user = ? AND is_read = 0
                    """)) {
                statement.setString(1, me);
                statement.setString(2, peer);
                return statement.executeUpdate();
            }
        }, 0);
        return count == null ? 0 : count;
    }

    public long count() {
        if (!db.isAvailable()) {
            return memory.messageCount();
        }
        Long count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM tb_message");
                 ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }, 0L);
        return count == null ? 0L : count;
    }

    /** 便于自测：导出内存模式下的全部消息（数据库模式下返回空，自测只断言内存语义） */
    public List<Message> snapshotForTest() {
        if (db.isAvailable()) {
            return Collections.emptyList();
        }
        return memory.allMessages();
    }

    // ------------------------------------------------------------------ 内部

    private static String lowerBound(String from) {
        return TimeUtil.isBlank(from) ? "1970-01-01 00:00:00" : TimeUtil.normalize(from);
    }

    /** 结束边界只给到日期时补到当日 23:59:59，避免漏掉当天消息 */
    private static String upperBound(String to) {
        if (TimeUtil.isBlank(to)) {
            return "2999-12-31 23:59:59";
        }
        String trimmed = to.trim();
        if (trimmed.length() == 10) {
            return trimmed + " 23:59:59";
        }
        return TimeUtil.normalize(trimmed);
    }

    private static Message read(ResultSet rs) throws SQLException {
        return new Message(
                DbUtil.lng(rs, "id"),
                DbUtil.str(rs, "from_user"),
                DbUtil.str(rs, "to_user"),
                DbUtil.lng(rs, "group_id"),
                DbUtil.raw(rs, "content"),
                DbUtil.str(rs, "msg_type"),
                DbUtil.bool(rs, "is_delivered"),
                DbUtil.bool(rs, "is_read"),
                DbUtil.time(rs, "created_at"));
    }
}
