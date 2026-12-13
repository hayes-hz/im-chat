package client.model;

import common.Codec;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一个会话的标识：要么是「和某个人的私聊」，要么是「某个群的群聊」。
 * <p>
 * <b>为什么要专门建一个类？</b>
 * 会话窗、历史查询、消息路由都需要回答「这个会话是谁」。如果到处传
 * {@code peer}/{@code groupId} 两个游离参数，很容易出现「groupId=0 时忘了看 peer」
 * 之类的分支遗漏。用一个不可变对象承载，并提供 {@link #key()} 作为 Map 的键、
 * {@link #toQueryFields()} 作为历史查询参数，三处逻辑就统一了。
 */
public record ConversationTarget(String peer, long groupId, String title) {

    public static ConversationTarget ofUser(String peer, String title) {
        return new ConversationTarget(peer == null ? "" : peer, 0, title == null ? peer : title);
    }

    public static ConversationTarget ofGroup(long groupId, String title) {
        return new ConversationTarget("", groupId, title == null ? ("群 " + groupId) : title);
    }

    public boolean isGroup() {
        return groupId > 0;
    }

    /**
     * 会话键的形状说明：私聊键由 {@link ClientState#keyOfUser} 计算（需要当前登录用户名参与排序），
     * 群聊键是 {@code g:群号}。这里不直接提供 {@code key()}，
     * 是因为会话键必须包含「当前登录用户」才能保证 A→B 与 B→A 落在同一个键上——
     * 把这件事交给持有用户名的 {@link ClientState} 更不容易出错。
     */
    public Map<String, String> toQueryFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("peer", peer);
        fields.put("groupId", String.valueOf(groupId));
        return fields;
    }

    /** 从服务端回包还原会话标识（HISTORY_RESP 里带回 peer/groupId） */
    public static ConversationTarget fromFields(Map<String, String> fields) {
        long groupId = Codec.getLong(fields, "groupId", 0);
        String peer = Codec.get(fields, "peer", "");
        return groupId > 0 ? ofGroup(groupId, "群 " + groupId) : ofUser(peer, peer);
    }
}
