package common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 好友申请，对应 {@code tb_friend_request} 一行。
 * <p>
 * 状态用三个字符串常量而不是布尔：{@code PENDING/ACCEPTED/REJECTED}。
 * 用布尔「是否已处理」会丢掉「被拒绝」这一状态，之后既无法向申请人展示正确结果，
 * 也无法做「同一对用户之间只允许一条待处理申请」的去重判断。
 */
public record FriendRequest(long id,
                            String fromUser,
                            String toUser,
                            String message,
                            String status,
                            String createdAt,
                            String fromNickname) {

    public static final String PENDING = "PENDING";
    public static final String ACCEPTED = "ACCEPTED";
    public static final String REJECTED = "REJECTED";

    public boolean isPending() {
        return PENDING.equals(status);
    }

    public Map<String, String> toFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id", String.valueOf(id));
        fields.put("fromUser", fromUser == null ? "" : fromUser);
        fields.put("toUser", toUser == null ? "" : toUser);
        fields.put("fromName", fromNickname == null || fromNickname.isBlank() ? fromUser : fromNickname);
        fields.put("message", message == null ? "" : message);
        fields.put("status", status == null ? PENDING : status);
        fields.put("createdAt", createdAt == null ? "" : createdAt);
        return fields;
    }

    public static FriendRequest fromFields(Map<String, String> fields) {
        return new FriendRequest(
                Codec.getLong(fields, "id", 0),
                Codec.get(fields, "fromUser", ""),
                Codec.get(fields, "toUser", ""),
                Codec.get(fields, "message", ""),
                Codec.get(fields, "status", PENDING),
                Codec.get(fields, "createdAt", ""),
                Codec.get(fields, "fromName", ""));
    }
}
