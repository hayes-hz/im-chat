package common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 群成员，对应 {@code tb_group_member} 一行。
 * <p>
 * 角色只有两种：{@code OWNER} 与 {@code MEMBER}。
 * 之所以不直接「用群主 id 判断谁是群主」，是因为成员表还需要承载
 * 「谁被邀请进来的、什么时候进来的」等属性；把角色也放进来，权限判断就只需查成员表一次，
 * 不必再回表查群信息。
 */
public record GroupMember(long groupId,
                          long userId,
                          String username,
                          String nickname,
                          String role,
                          String joinedAt) {

    public static final String OWNER = "OWNER";
    public static final String MEMBER = "MEMBER";

    public boolean isOwner() {
        return OWNER.equals(role);
    }

    public String displayName() {
        return nickname == null || nickname.isBlank() ? username : nickname;
    }

    public Map<String, String> toFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("groupId", String.valueOf(groupId));
        fields.put("userId", String.valueOf(userId));
        fields.put("username", username == null ? "" : username);
        fields.put("nickname", nickname == null ? "" : nickname);
        fields.put("role", role == null ? MEMBER : role);
        fields.put("joinedAt", joinedAt == null ? "" : joinedAt);
        return fields;
    }

    public static GroupMember fromFields(Map<String, String> fields) {
        return new GroupMember(
                Codec.getLong(fields, "groupId", 0),
                Codec.getLong(fields, "userId", 0),
                Codec.get(fields, "username", ""),
                Codec.get(fields, "nickname", ""),
                Codec.get(fields, "role", MEMBER),
                Codec.get(fields, "joinedAt", ""));
    }
}
