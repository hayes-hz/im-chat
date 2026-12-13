package server.db;

import common.ChatGroup;
import common.GroupMember;
import db.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 群组与群成员 DAO。
 * <p>
 * <b>建群为什么要放在事务里？</b>
 * 「创建群」实际是两件事：写 {@code tb_chat_group} 一行，并把创建者以 OWNER 身份写进
 * {@code tb_group_member}。如果第二步失败，就会留下一个<b>没有成员的孤儿群</b>——
 * 谁都看不到它（列表按成员表查），却又真实占了群号。
 * 因此两步必须在同一事务中完成，并由第一步返回的自增主键贯穿两步。
 * <p>
 * <b>成员列表的排序为什么放 SQL 里？</b>
 * 群成员永远是「群主在最前、其余按昵称」，这是稳定不变的展示规则。
 * 放在 SQL 里排序，界面拿到就能直接渲染，将来若改成分页也不用改界面。
 */
public final class GroupDao {

    private final DatabaseManager db = DatabaseManager.getInstance();
    private final MemoryStore memory = MemoryStore.getInstance();

    /**
     * 创建群并把创建者写为群主。
     *
     * @return 建群成功返回群实体，用户不存在或写入失败返回 empty
     */
    public Optional<ChatGroup> createGroup(String name, String ownerUsername, String announcement) {
        if (!db.isAvailable()) {
            return Optional.ofNullable(memory.createGroup(name, ownerUsername, announcement));
        }
        return db.inTransaction(connection -> {
            long groupId;
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO tb_chat_group (name, owner_id, announcement, created_at)
                    SELECT ?, u.id, ?, NOW() FROM tb_user u WHERE u.username = ?
                    """, Statement.RETURN_GENERATED_KEYS)) {
                statement.setString(1, name);
                statement.setString(2, announcement == null ? "" : announcement);
                statement.setString(3, ownerUsername);
                if (statement.executeUpdate() == 0) {
                    return Optional.<ChatGroup>empty();
                }
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    groupId = keys.next() ? keys.getLong(1) : 0;
                }
            }
            if (groupId == 0) {
                return Optional.<ChatGroup>empty();
            }
            insertMember(connection, groupId, ownerUsername, GroupMember.OWNER);
            return Optional.of(new ChatGroup(groupId, name, 0, ownerUsername,
                    announcement == null ? "" : announcement, common.TimeUtil.now(), 1));
        }, Optional.<ChatGroup>empty());
    }

    /** 我加入的所有群，带群主昵称与成员数 */
    public List<ChatGroup> listByUser(String username) {
        if (!db.isAvailable()) {
            return memory.groupsOf(username);
        }
        List<ChatGroup> result = db.withConnection(connection -> {
            List<ChatGroup> groups = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT g.id, g.name, g.owner_id,
                           COALESCE(NULLIF(o.nickname, ''), o.username) AS owner_name,
                           g.announcement, g.created_at,
                           (SELECT COUNT(*) FROM tb_group_member m2 WHERE m2.group_id = g.id) AS member_count
                    FROM tb_chat_group g
                    JOIN tb_group_member m ON m.group_id = g.id
                    JOIN tb_user u ON u.id = m.user_id
                    LEFT JOIN tb_user o ON o.id = g.owner_id
                    WHERE u.username = ?
                    ORDER BY g.created_at DESC
                    """)) {
                statement.setString(1, username);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        groups.add(readGroup(rs));
                    }
                }
            }
            return groups;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    public List<GroupMember> listMembers(long groupId) {
        if (!db.isAvailable()) {
            return memory.membersOf(groupId);
        }
        List<GroupMember> result = db.withConnection(connection -> {
            List<GroupMember> members = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT m.group_id, m.user_id, u.username, u.nickname, m.role, m.joined_at
                    FROM tb_group_member m
                    JOIN tb_user u ON u.id = m.user_id
                    WHERE m.group_id = ?
                    ORDER BY FIELD(m.role, 'OWNER', 'MEMBER'), u.nickname
                    """)) {
                statement.setLong(1, groupId);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        members.add(readMember(rs));
                    }
                }
            }
            return members;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    public boolean addMember(long groupId, String username) {
        if (!db.isAvailable()) {
            return memory.addMember(groupId, username);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            if (isMemberIn(connection, groupId, username)) {
                return true;
            }
            return insertMember(connection, groupId, username, GroupMember.MEMBER);
        }, Boolean.FALSE));
    }

    public boolean removeMember(long groupId, String username) {
        if (!db.isAvailable()) {
            return memory.removeMember(groupId, username);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    DELETE FROM tb_group_member
                    WHERE group_id = ? AND user_id = (SELECT id FROM tb_user WHERE username = ?)
                    """)) {
                statement.setLong(1, groupId);
                statement.setString(2, username);
                return statement.executeUpdate() > 0;
            }
        }, Boolean.FALSE));
    }

    public boolean updateAnnouncement(long groupId, String announcement) {
        if (!db.isAvailable()) {
            return memory.updateAnnouncement(groupId, announcement);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE tb_chat_group SET announcement = ? WHERE id = ?")) {
                statement.setString(1, announcement == null ? "" : announcement);
                statement.setLong(2, groupId);
                return statement.executeUpdate() > 0;
            }
        }, Boolean.FALSE));
    }

    public Optional<ChatGroup> findById(long groupId) {
        if (!db.isAvailable()) {
            return Optional.ofNullable(memory.groupById(groupId));
        }
        return db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT g.id, g.name, g.owner_id,
                           COALESCE(NULLIF(o.nickname, ''), o.username) AS owner_name,
                           g.announcement, g.created_at,
                           (SELECT COUNT(*) FROM tb_group_member m2 WHERE m2.group_id = g.id) AS member_count
                    FROM tb_chat_group g
                    LEFT JOIN tb_user o ON o.id = g.owner_id
                    WHERE g.id = ?
                    """)) {
                statement.setLong(1, groupId);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? Optional.of(readGroup(rs)) : Optional.<ChatGroup>empty();
                }
            }
        }, Optional.<ChatGroup>empty());
    }

    public boolean isMember(long groupId, String username) {
        if (!db.isAvailable()) {
            return memory.isMember(groupId, username);
        }
        return Boolean.TRUE.equals(db.withConnection(connection ->
                isMemberIn(connection, groupId, username), Boolean.FALSE));
    }

    public boolean isOwner(long groupId, String username) {
        if (!db.isAvailable()) {
            return memory.isOwner(groupId, username);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT 1 FROM tb_group_member
                    WHERE group_id = ? AND role = 'OWNER'
                      AND user_id = (SELECT id FROM tb_user WHERE username = ?)
                    """)) {
                statement.setLong(1, groupId);
                statement.setString(2, username);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next();
                }
            }
        }, Boolean.FALSE));
    }

    /** 群内全部成员的用户名（群消息广播的收件人集合） */
    public List<String> memberUsernames(long groupId) {
        if (!db.isAvailable()) {
            return memory.memberUsernames(groupId);
        }
        List<String> result = db.withConnection(connection -> {
            List<String> names = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT u.username FROM tb_group_member m
                    JOIN tb_user u ON u.id = m.user_id
                    WHERE m.group_id = ?
                    """)) {
                statement.setLong(1, groupId);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        names.add(DbUtil.str(rs, "username"));
                    }
                }
            }
            return names;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    public int count() {
        if (!db.isAvailable()) {
            return memory.groupCount();
        }
        Integer count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM tb_chat_group");
                 ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }, 0);
        return count == null ? 0 : count;
    }

    // ------------------------------------------------------------------ 内部

    private static boolean insertMember(Connection connection, long groupId, String username, String role)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO tb_group_member (group_id, user_id, role, joined_at)
                SELECT ?, u.id, ?, NOW() FROM tb_user u WHERE u.username = ?
                """)) {
            statement.setLong(1, groupId);
            statement.setString(2, role);
            statement.setString(3, username);
            return statement.executeUpdate() > 0;
        }
    }

    private static boolean isMemberIn(Connection connection, long groupId, String username) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM tb_group_member
                WHERE group_id = ? AND user_id = (SELECT id FROM tb_user WHERE username = ?)
                """)) {
            statement.setLong(1, groupId);
            statement.setString(2, username);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static ChatGroup readGroup(ResultSet rs) throws SQLException {
        return new ChatGroup(
                DbUtil.lng(rs, "id"),
                DbUtil.str(rs, "name"),
                DbUtil.lng(rs, "owner_id"),
                DbUtil.str(rs, "owner_name"),
                DbUtil.raw(rs, "announcement"),
                DbUtil.time(rs, "created_at"),
                DbUtil.intVal(rs, "member_count"));
    }

    private static GroupMember readMember(ResultSet rs) throws SQLException {
        return new GroupMember(
                DbUtil.lng(rs, "group_id"),
                DbUtil.lng(rs, "user_id"),
                DbUtil.str(rs, "username"),
                DbUtil.str(rs, "nickname"),
                DbUtil.str(rs, "role"),
                DbUtil.time(rs, "joined_at"));
    }
}
