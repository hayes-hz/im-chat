package common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 用户实体，对应 {@code tb_user} 一行。
 * <p>
 * <b>为什么 {@link #toFields()} 里没有密码字段？</b>
 * 这是刻意的安全取舍：实体是用来跨网络与跨层传递的，口令哈希只在
 * 「登录校验」这一处由 DAO 内部读取，任何推送给客户端或写进日志的地方都不应该带上它。
 * 把「不外泄」做成实体的默认行为，比在每个调用点提醒自己「记得别放密码」可靠得多。
 * <p>
 * {@code status} 取值见 {@link UserStatus}；{@code lastLogin}/{@code createdAt}
 * 在内存兜底模式下允许为空串。
 */
public record User(long id,
                   String username,
                   String passwordHash,
                   String nickname,
                   String avatarPath,
                   String status,
                   String lastLogin,
                   String createdAt) {

    /** 界面上优先显示昵称，昵称为空时退回用户名 */
    public String displayName() {
        return nickname == null || nickname.isBlank() ? username : nickname;
    }

    public boolean isOnline() {
        return UserStatus.visibleAsOnline(status);
    }

    /** 转成协议字段：不含 password_hash */
    public Map<String, String> toFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id", String.valueOf(id));
        fields.put("username", username == null ? "" : username);
        fields.put("nickname", nickname == null ? "" : nickname);
        fields.put("avatar", avatarPath == null ? "" : avatarPath);
        fields.put("status", status == null ? UserStatus.OFFLINE : status);
        fields.put("lastLogin", lastLogin == null ? "" : lastLogin);
        return fields;
    }

    public static User fromFields(Map<String, String> fields) {
        return new User(
                Codec.getLong(fields, "id", 0),
                Codec.get(fields, "username", ""),
                Codec.get(fields, "passwordHash", ""),
                Codec.get(fields, "nickname", ""),
                Codec.get(fields, "avatar", ""),
                Codec.get(fields, "status", UserStatus.OFFLINE),
                Codec.get(fields, "lastLogin", ""),
                Codec.get(fields, "createdAt", ""));
    }

    /** 拷贝并改状态：状态是高频变化字段，用它避免到处 new 完整对象 */
    public User withStatus(String newStatus) {
        return new User(id, username, passwordHash, nickname, avatarPath, newStatus, lastLogin, createdAt);
    }

    public User withProfile(String newNickname, String newAvatar) {
        return new User(id, username, passwordHash, newNickname, newAvatar, status, lastLogin, createdAt);
    }
}
