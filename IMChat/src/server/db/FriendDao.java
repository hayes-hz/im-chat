package server.db;

import common.Friend;
import common.FriendRequest;
import common.TimeUtil;
import db.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 好友关系与好友申请 DAO。
 * <p>
 * <b>为什么用「用户名」做参数而不是 id？</b>
 * 协议里传的是用户名（登录名的语义最稳定），而表里存的是数字 id。
 * 因此 SQL 里统一用 {@code INSERT ... SELECT} / 子查询把用户名翻译成 id，
 * 让「翻译」这一步留在数据库端一次完成，避免「先查一次 id、再插一次」的两趟往返，
 * 也顺便消除了「查到 id 之后用户被删」的时序缝隙。
 * <p>
 * <b>好友关系为什么必须放在一个事务里？</b>
 * 单向关系是不合法状态：A 的好友列表里有 B，B 却没有 A，会出现「我给他发消息他收得到，
 * 他点我的资料却显示陌生人」这类怪现象。因此在 {@link DatabaseManager#inTransaction}
 * 里成对写入，要么两条都在、要么都不在。
 */
public final class FriendDao {

    private final DatabaseManager db = DatabaseManager.getInstance();
    private final MemoryStore memory = MemoryStore.getInstance();

    /** 我的好友列表，已按分组名与昵称排好序 */
    public List<Friend> listByUser(String username) {
        if (!db.isAvailable()) {
            return memory.friendsOf(username);
        }
        List<Friend> result = db.withConnection(connection -> {
            List<Friend> friends = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT f.id, f.user_id, f.friend_id, f.group_name, f.created_at,
                           u.username, u.nickname, u.status
                    FROM tb_friend f
                    JOIN tb_user u ON u.id = f.friend_id
                    WHERE f.user_id = (SELECT id FROM tb_user WHERE username = ?)
                    ORDER BY f.group_name, u.nickname
                    """)) {
                statement.setString(1, username);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        friends.add(readFriend(rs));
                    }
                }
            }
            return friends;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    /** 两人之间是否已是好友（只看单向即可：成对写入保证双向一致） */
    public boolean existsRelation(String user, String friend) {
        if (!db.isAvailable()) {
            return memory.relationExists(user, friend);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT 1
                    FROM tb_friend f
                    JOIN tb_user a ON a.id = f.user_id
                    JOIN tb_user b ON b.id = f.friend_id
                    WHERE a.username = ? AND b.username = ?
                    LIMIT 1
                    """)) {
                statement.setString(1, user);
                statement.setString(2, friend);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next();
                }
            }
        }, Boolean.FALSE));
    }

    /**
     * 建立双向好友关系（一个事务里写两条）。
     * <p>
     * 用 {@code INSERT IGNORE} 之外的方式处理重复：先判断是否已存在，
     * 已存在就整体视为成功（幂等）。这样「重复同意友好申请」不会报错，界面逻辑更简单。
     */
    public boolean addPair(String userA, String userB, String groupName) {
        if (userA == null || userB == null || userA.isBlank() || userB.isBlank()) {
            return false;
        }
        if (!db.isAvailable()) {
            return memory.addFriendPair(userA, userB, groupName);
        }
        if (existsRelation(userA, userB)) {
            return true;
        }
        String group = groupName == null || groupName.isBlank() ? Friend.DEFAULT_GROUP : groupName;
        Boolean ok = db.inTransaction(connection -> insertRelation(connection, userA, userB, group)
                && insertRelation(connection, userB, userA, group), Boolean.FALSE);
        return Boolean.TRUE.equals(ok);
    }

    private static boolean insertRelation(Connection connection, String user, String friend, String group)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO tb_friend (user_id, friend_id, group_name, created_at)
                SELECT a.id, b.id, ?, NOW()
                FROM tb_user a, tb_user b
                WHERE a.username = ? AND b.username = ?
                """)) {
            statement.setString(1, group);
            statement.setString(2, user);
            statement.setString(3, friend);
            return statement.executeUpdate() > 0;
        }
    }

    /** 删除双向好友关系（事务内两条 DELETE） */
    public boolean deletePair(String userA, String userB) {
        if (!db.isAvailable()) {
            return memory.deletePair(userA, userB);
        }
        Boolean ok = db.inTransaction(connection -> deleteRelation(connection, userA, userB)
                && deleteRelation(connection, userB, userA), Boolean.FALSE);
        return Boolean.TRUE.equals(ok);
    }

    private static boolean deleteRelation(Connection connection, String user, String friend) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                DELETE FROM tb_friend
                WHERE user_id = (SELECT id FROM tb_user WHERE username = ?)
                  AND friend_id = (SELECT id FROM tb_user WHERE username = ?)
                """)) {
            statement.setString(1, user);
            statement.setString(2, friend);
            statement.executeUpdate();
            return true;
        }
    }

    /** 修改某个好友所在的分组 */
    public boolean updateGroup(String user, String friend, String groupName) {
        if (!db.isAvailable()) {
            return memory.updateFriendGroup(user, friend, groupName);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE tb_friend SET group_name = ?
                    WHERE user_id = (SELECT id FROM tb_user WHERE username = ?)
                      AND friend_id = (SELECT id FROM tb_user WHERE username = ?)
                    """)) {
                statement.setString(1, groupName);
                statement.setString(2, user);
                statement.setString(3, friend);
                return statement.executeUpdate() > 0;
            }
        }, Boolean.FALSE));
    }

    /** 好友关系总条数（双向计数），供自测与统计展示使用 */
    public int countAll() {
        if (!db.isAvailable()) {
            return memory.friendCount();
        }
        Integer count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM tb_friend");
                 ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }, 0);
        return count == null ? 0 : count;
    }

    // ------------------------------------------------------------------ 好友申请

    /** 创建好友申请；已存在待处理申请时返回 empty（避免重复刷申请） */
    public Optional<FriendRequest> createRequest(String fromUser, String toUser, String message) {
        if (!db.isAvailable()) {
            return Optional.ofNullable(memory.createRequest(fromUser, toUser, message));
        }
        if (hasPending(fromUser, toUser)) {
            return Optional.empty();
        }
        return db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO tb_friend_request (from_user, to_user, message, status, created_at)
                    VALUES (?, ?, ?, 'PENDING', NOW())
                    """, java.sql.Statement.RETURN_GENERATED_KEYS)) {
                statement.setString(1, fromUser);
                statement.setString(2, toUser);
                statement.setString(3, message == null ? "" : message);
                if (statement.executeUpdate() == 0) {
                    return Optional.<FriendRequest>empty();
                }
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    long id = keys.next() ? keys.getLong(1) : 0;
                    return Optional.of(new FriendRequest(id, fromUser, toUser,
                            message == null ? "" : message, FriendRequest.PENDING, TimeUtil.now(), fromUser));
                }
            }
        }, Optional.<FriendRequest>empty());
    }

    public boolean hasPending(String fromUser, String toUser) {
        if (!db.isAvailable()) {
            return memory.hasPending(fromUser, toUser);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT 1 FROM tb_friend_request
                    WHERE from_user = ? AND to_user = ? AND status = 'PENDING' LIMIT 1
                    """)) {
                statement.setString(1, fromUser);
                statement.setString(2, toUser);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next();
                }
            }
        }, Boolean.FALSE));
    }

    /** 我收到的好友申请（仅待处理），带申请人昵称 */
    public List<FriendRequest> pendingRequests(String toUser) {
        if (!db.isAvailable()) {
            return memory.pendingRequests(toUser);
        }
        List<FriendRequest> result = db.withConnection(connection -> {
            List<FriendRequest> requests = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT r.id, r.from_user, r.to_user, r.message, r.status, r.created_at,
                           COALESCE(NULLIF(u.nickname, ''), r.from_user) AS from_name
                    FROM tb_friend_request r
                    LEFT JOIN tb_user u ON u.username = r.from_user
                    WHERE r.to_user = ? AND r.status = 'PENDING'
                    ORDER BY r.created_at DESC
                    """)) {
                statement.setString(1, toUser);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        requests.add(readRequest(rs));
                    }
                }
            }
            return requests;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    public Optional<FriendRequest> findRequest(long id) {
        if (!db.isAvailable()) {
            return Optional.ofNullable(memory.requestById(id));
        }
        return db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT r.id, r.from_user, r.to_user, r.message, r.status, r.created_at,
                           COALESCE(NULLIF(u.nickname, ''), r.from_user) AS from_name
                    FROM tb_friend_request r
                    LEFT JOIN tb_user u ON u.username = r.from_user
                    WHERE r.id = ?
                    """)) {
                statement.setLong(1, id);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? Optional.of(readRequest(rs)) : Optional.<FriendRequest>empty();
                }
            }
        }, Optional.<FriendRequest>empty());
    }

    public boolean updateRequestStatus(long id, String status) {
        if (!db.isAvailable()) {
            return memory.updateRequestStatus(id, status);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE tb_friend_request SET status = ? WHERE id = ?")) {
                statement.setString(1, status);
                statement.setLong(2, id);
                return statement.executeUpdate() > 0;
            }
        }, Boolean.FALSE));
    }

    private static Friend readFriend(ResultSet rs) throws SQLException {
        return new Friend(
                DbUtil.lng(rs, "id"),
                DbUtil.lng(rs, "user_id"),
                DbUtil.lng(rs, "friend_id"),
                DbUtil.str(rs, "username"),
                DbUtil.str(rs, "group_name"),
                DbUtil.time(rs, "created_at"),
                DbUtil.str(rs, "nickname"),
                DbUtil.str(rs, "status"));
    }

    private static FriendRequest readRequest(ResultSet rs) throws SQLException {
        return new FriendRequest(
                DbUtil.lng(rs, "id"),
                DbUtil.str(rs, "from_user"),
                DbUtil.str(rs, "to_user"),
                DbUtil.raw(rs, "message"),
                DbUtil.str(rs, "status"),
                DbUtil.time(rs, "created_at"),
                DbUtil.str(rs, "from_name"));
    }
}
