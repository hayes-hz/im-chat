package common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 消息实体，对应 {@code tb_message} 一行，单聊与群聊共用一张表。
 * <p>
 * <b>为什么单聊群聊共表？</b>
 * 两者字段 90% 重合（发送者、内容、类型、时间、已读），差异只在「收件人是某个人」还是「收件人是某个群」。
 * 共表后历史查询可以写一条 SQL 拉出两个会话的全部记录，按时间排序即可还原真实聊天顺序——
 * 这对「同一个界面里展示我参与的所有会话」非常关键。约定：
 * <ul>
 *   <li>单聊：{@code toUser} 有效，{@code groupId} 为 0；</li>
 *   <li>群聊：{@code groupId} 有效，{@code toUser} 存空串。</li>
 * </ul>
 * {@code delivered}/{@code read} 两个标记支撑「消息回执」与「离线补发」：
 * 落库时 delivered=0，成功推给在线客户端后置 1；对方打开会话后回执再把 read 置 1。
 */
public record Message(long id,
                      String fromUser,
                      String toUser,
                      long groupId,
                      String content,
                      String msgType,
                      boolean delivered,
                      boolean read,
                      String createdAt) {

    public static final String TYPE_TEXT = "TEXT";
    public static final String TYPE_IMAGE = "IMAGE";
    public static final String TYPE_FILE = "FILE";
    public static final String TYPE_SYSTEM = "SYSTEM";

    public boolean isGroupMessage() {
        return groupId > 0;
    }

    public Map<String, String> toFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id", String.valueOf(id));
        fields.put("from", fromUser == null ? "" : fromUser);
        fields.put("to", toUser == null ? "" : toUser);
        fields.put("groupId", String.valueOf(groupId));
        fields.put("content", content == null ? "" : content);
        fields.put("type", msgType == null ? TYPE_TEXT : msgType);
        fields.put("delivered", Codec.bool(delivered));
        fields.put("read", Codec.bool(read));
        fields.put("time", createdAt == null ? "" : createdAt);
        return fields;
    }

    public static Message fromFields(Map<String, String> fields) {
        return new Message(
                Codec.getLong(fields, "id", 0),
                Codec.get(fields, "from", ""),
                Codec.get(fields, "to", ""),
                Codec.getLong(fields, "groupId", 0),
                Codec.get(fields, "content", ""),
                Codec.get(fields, "type", TYPE_TEXT),
                Codec.getBool(fields, "delivered", false),
                Codec.getBool(fields, "read", false),
                Codec.get(fields, "time", ""));
    }

    /**
     * 会话键：把「和谁聊」归一化成稳定的字符串，用来给消息做分组。
     * <p>
     * 单聊用「两个用户名排序后拼接」，保证 A→B 与 B→A 落在同一个会话里；
     * 群聊直接用 {@code group#id}。
     */
    public static String conversationKey(String userA, String userB) {
        String a = userA == null ? "" : userA;
        String b = userB == null ? "" : userB;
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }

    public static String groupConversationKey(long groupId) {
        return "group#" + groupId;
    }
}
