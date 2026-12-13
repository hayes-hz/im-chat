package server.db;

import common.User;
import common.UserStatus;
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
 * 用户表 DAO。
 * <p>
 * <b>统一的双路径写法</b>：每个方法先问一次 {@link DatabaseManager#isAvailable()}，
 * 可用就走 SQL，不可用就转给 {@link MemoryStore}。这样「有没有数据库」这件事
 * 被完全局部化在这一层，上层的业务处理器与界面代码都不需要知道自己跑在哪种模式下。
 * <p>
 * <b>为什么全部用 PreparedStatement？</b>
 * 用户名、昵称、聊天内容全部来自用户输入，字符串拼 SQL 会直接产生 SQL 注入。
 * 预编译语句把参数与语句结构分离，注入风险从根上消除；
 * 附带的好处是同一 SQL 在 MySQL 端可复用执行计划。
 */
public final class UserDao {

    private final DatabaseManager db = DatabaseManager.getInstance();
    private final MemoryStore memory = MemoryStore.getInstance();

    private static final String COLUMNS =
            "id, username, password_hash, nickname, avatar_path, status, last_login, created_at";

    public Optional<User> findByUsername(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        if (!db.isAvailable()) {
            return Optional.ofNullable(memory.userByName(username));
        }
        return db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM tb_user WHERE username = ?")) {
                statement.setString(1, username);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? Optional.of(read(rs)) : Optional.<User>empty();
                }
            }
        }, Optional.<User>empty());
    }

    public Optional<User> findById(long id) {
        if (!db.isAvailable()) {
            return Optional.ofNullable(memory.userById(id));
        }
        return db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM tb_user WHERE id = ?")) {
                statement.setLong(1, id);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? Optional.of(read(rs)) : Optional.<User>empty();
                }
            }
        }, Optional.<User>empty());
    }

    public boolean existsUsername(String username) {
        if (!db.isAvailable()) {
            return memory.userExists(username);
        }
        Boolean exists = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT 1 FROM tb_user WHERE username = ? LIMIT 1")) {
                statement.setString(1, username);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next();
                }
            }
        }, Boolean.FALSE);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * 注册新用户。
     *
     * @return 写入成功返回完整实体（含自增主键），用户名已存在返回 empty
     */
    public Optional<User> insert(String username, String passwordHash, String nickname) {
        if (!db.isAvailable()) {
            return Optional.ofNullable(memory.insertUser(username, passwordHash, nickname));
        }
        return db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO tb_user (username, password_hash, nickname, avatar_path, status, created_at)"
                            + " VALUES (?, ?, ?, '', ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS)) {
                statement.setString(1, username);
                statement.setString(2, passwordHash);
                statement.setString(3, nickname == null || nickname.isBlank() ? username : nickname);
                statement.setString(4, UserStatus.OFFLINE);
                if (statement.executeUpdate() == 0) {
                    return Optional.<User>empty();
                }
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    long id = keys.next() ? keys.getLong(1) : 0;
                    return Optional.of(new User(id, username, passwordHash,
                            nickname == null || nickname.isBlank() ? username : nickname,
                            "", UserStatus.OFFLINE, "", common.TimeUtil.now()));
                }
            }
        }, Optional.<User>empty());
    }

    public boolean updateStatus(String username, String status) {
        if (!db.isAvailable()) {
            return memory.updateStatus(username, status);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE tb_user SET status = ? WHERE username = ?")) {
                statement.setString(1, status);
                statement.setString(2, username);
                return statement.executeUpdate() > 0;
            }
        }, Boolean.FALSE));
    }

    public boolean updateProfile(String username, String nickname, String avatarPath) {
        if (!db.isAvailable()) {
            return memory.updateProfile(username, nickname, avatarPath);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE tb_user SET nickname = ?, avatar_path = ? WHERE username = ?")) {
                statement.setString(1, nickname);
                statement.setString(2, avatarPath == null ? "" : avatarPath);
                statement.setString(3, username);
                return statement.executeUpdate() > 0;
            }
        }, Boolean.FALSE));
    }

    public boolean touchLastLogin(String username) {
        if (!db.isAvailable()) {
            return memory.touchLastLogin(username);
        }
        return Boolean.TRUE.equals(db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE tb_user SET last_login = NOW() WHERE username = ?")) {
                statement.setString(1, username);
                return statement.executeUpdate() > 0;
            }
        }, Boolean.FALSE));
    }

    /** 按用户名或昵称模糊搜索，结果排除自己 */
    public List<User> search(String keyword, String excludeUsername, int limit) {
        if (!db.isAvailable()) {
            return memory.searchUsers(keyword, excludeUsername, limit);
        }
        List<User> result = db.withConnection(connection -> {
            List<User> users = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + COLUMNS + " FROM tb_user"
                            + " WHERE username <> ? AND (username LIKE ? OR nickname LIKE ?)"
                            + " ORDER BY username LIMIT ?")) {
                String like = "%" + (keyword == null ? "" : keyword.trim()) + "%";
                statement.setString(1, excludeUsername == null ? "" : excludeUsername);
                statement.setString(2, like);
                statement.setString(3, like);
                statement.setInt(4, limit);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        users.add(read(rs));
                    }
                }
            }
            return users;
        }, new ArrayList<>());
        return result == null ? new ArrayList<>() : result;
    }

    /** 注册用户总数，供「关于」对话框与自测统计展示 */
    public int count() {
        if (!db.isAvailable()) {
            return memory.userCount();
        }
        Integer count = db.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM tb_user");
                 ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }, 0);
        return count == null ? 0 : count;
    }

    private static User read(ResultSet rs) throws SQLException {
        return new User(
                DbUtil.lng(rs, "id"),
                DbUtil.str(rs, "username"),
                DbUtil.str(rs, "password_hash"),
                DbUtil.str(rs, "nickname"),
                DbUtil.str(rs, "avatar_path"),
                DbUtil.str(rs, "status"),
                DbUtil.time(rs, "last_login"),
                DbUtil.time(rs, "created_at"));
    }
}
