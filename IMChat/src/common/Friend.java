package common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 好友关系条目，对应 {@code tb_friend} 一行，并冗余携带对端资料用于列表展示。
 * <p>
 * <b>为什么需要 {@code friendUsername}？</b>
 * 表里存的是数字 id，而协议与聊天路由全部以用户名为主键（用户名是登录名，语义稳定）。
 * 如果列表里只给 id，界面想做「点好友开聊天窗」就得再发一次「id 换用户名」的请求。
 * 让 SQL 一次 JOIN 把用户名带出来，界面拿到的就是可直接使用的数据。
 * <p>
 * <b>为什么冗余 {@code friendNickname}/{@code friendStatus}？</b>
 * 好友列表每刷新一次都要显示对端昵称与在线状态。若不在一次查询里带出来，
 * 界面就要为每个好友再查一次用户表（典型的 N+1 查询）。
 * <p>
 * 数据库侧好友关系<b>双向各存一条</b>（A→B 与 B→A），
 * 这样「查我的好友」永远是 {@code WHERE user_id = ?}，不需要 OR 条件，索引也能用满。
 */
public record Friend(long id,
                     long userId,
                     long friendId,
                     String friendUsername,
                     String groupName,
                     String createdAt,
                     String friendNickname,
                     String friendStatus) {

    /** 默认分组名 */
    public static final String DEFAULT_GROUP = "我的好友";

    public boolean isOnline() {
        return UserStatus.visibleAsOnline(friendStatus);
    }

    public String displayName() {
        if (friendNickname != null && !friendNickname.isBlank()) {
            return friendNickname;
        }
        return friendUsername == null || friendUsername.isBlank()
                ? String.valueOf(friendId) : friendUsername;
    }

    /** 转成协议字段：以用户名为对外主键 */
    public Map<String, String> toFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id", String.valueOf(id));
        fields.put("userId", String.valueOf(userId));
        fields.put("friendId", String.valueOf(friendId));
        fields.put("username", friendUsername == null ? "" : friendUsername);
        fields.put("nickname", displayName());
        fields.put("group", groupName == null ? DEFAULT_GROUP : groupName);
        fields.put("status", friendStatus == null ? UserStatus.OFFLINE : friendStatus);
        fields.put("createdAt", createdAt == null ? "" : createdAt);
        return fields;
    }

    public static Friend fromFields(Map<String, String> fields) {
        return new Friend(
                Codec.getLong(fields, "id", 0),
                Codec.getLong(fields, "userId", 0),
                Codec.getLong(fields, "friendId", 0),
                Codec.get(fields, "username", ""),
                Codec.get(fields, "group", DEFAULT_GROUP),
                Codec.get(fields, "createdAt", ""),
                Codec.get(fields, "nickname", ""),
                Codec.get(fields, "status", UserStatus.OFFLINE));
    }
}
