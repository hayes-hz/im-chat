package common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 群组，对应 {@code tb_chat_group} 一行，冗余携带群主昵称与成员数。
 * <p>
 * 群公告单独存一列（而不是当成一条特殊消息）：公告是「当前状态」而非「历史事件」，
 * 新公告直接覆盖旧公告，用一列 varchar 语义最贴切，成员进群时一次查询即得。
 */
public record ChatGroup(long id,
                        String name,
                        long ownerId,
                        String ownerName,
                        String announcement,
                        String createdAt,
                        int memberCount) {

    public Map<String, String> toFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("id", String.valueOf(id));
        fields.put("name", name == null ? "" : name);
        fields.put("ownerId", String.valueOf(ownerId));
        fields.put("ownerName", ownerName == null ? "" : ownerName);
        fields.put("announcement", announcement == null ? "" : announcement);
        fields.put("createdAt", createdAt == null ? "" : createdAt);
        fields.put("memberCount", String.valueOf(memberCount));
        return fields;
    }

    public static ChatGroup fromFields(Map<String, String> fields) {
        return new ChatGroup(
                Codec.getLong(fields, "id", 0),
                Codec.get(fields, "name", ""),
                Codec.getLong(fields, "ownerId", 0),
                Codec.get(fields, "ownerName", ""),
                Codec.get(fields, "announcement", ""),
                Codec.get(fields, "createdAt", ""),
                Codec.getInt(fields, "memberCount", 0));
    }
}
