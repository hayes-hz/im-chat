package client.model;

import common.ChatGroup;
import common.Friend;
import common.GroupMember;
import common.Message;
import common.UserStatus;
import common.User;
import client.net.ChatClient;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 客户端的「模型」层：集中保存登录用户信息、好友/群/成员/会话记录与未读状态。
 * <p>
 * <b>为什么要有这一层？</b>
 * 课程知识点里的 MVC 分离，在客户端最容易走样的地方就是「界面直接持有网络连接、
 * 收到推送后直接改组件」。那样会让登录窗、主窗口、群管理窗、历史查询窗互相耦合，
 * 改一个都得动全部。这里把「状态」单独抽出来：
 * <ul>
 *   <li>{@code ChatClient} 只管收发字节；</li>
 *   <li>{@link ClientState} 保存并查询状态（模型）；</li>
 *   <li>各 {@code *Frame}/{@code *Panel} 只负责显示与事件（视图）；</li>
 *   <li>{@code MainFrame} 监听网络帧、更新模型、再刷新视图（控制器）。</li>
 * </ul>
 * <p>
 * <b>为什么用 ConcurrentHashMap？</b>
 * 网络帧的回调发生在读线程上，而界面刷新在 EDT 上，两边会同时读写这些集合。
 * 用并发容器是最省事的正确做法；返回给界面的集合一律是<b>新快照</b>，
 * 避免界面在遍历时被网络线程修改而抛 {@code ConcurrentModificationException}。
 */
public final class ClientState {

    private final ChatClient client = new ChatClient();

    private volatile String username = "";
    private volatile String nickname = "";
    private volatile String avatar = "";
    private volatile String status = UserStatus.ONLINE;
    private volatile long loginTime = System.currentTimeMillis();

    private final Map<String, Friend> friends = new ConcurrentHashMap<>();
    private final Map<Long, ChatGroup> groups = new ConcurrentHashMap<>();
    private final Map<Long, List<GroupMember>> groupMembers = new ConcurrentHashMap<>();
    /** 会话键 → 该会话已加载的消息（按时间升序） */
    private final Map<String, List<Message>> histories = new ConcurrentHashMap<>();
    /** 有未读消息的会话键 */
    private final Set<String> unread = ConcurrentHashMap.newKeySet();
    /** 服务器返回的总页数等分页信息 */
    private volatile int lastHistoryTotal;
    private volatile int lastHistoryPages;

    public ChatClient client() {
        return client;
    }

    // ------------------------------------------------------------------ 登录用户

    public String username() {
        return username;
    }

    public String nickname() {
        return nickname == null || nickname.isBlank() ? username : nickname;
    }

    public String avatar() {
        return avatar;
    }

    public String status() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status == null ? UserStatus.ONLINE : status;
    }

    public long loginTime() {
        return loginTime;
    }

    public void bindUser(User user) {
        this.username = user.username();
        this.nickname = user.displayName();
        this.avatar = user.avatarPath();
        this.status = user.status() == null ? UserStatus.ONLINE : user.status();
        this.loginTime = System.currentTimeMillis();
    }

    public void bindUser(String username, String nickname, String avatar) {
        this.username = username == null ? "" : username;
        this.nickname = nickname == null || nickname.isBlank() ? this.username : nickname;
        this.avatar = avatar == null ? "" : avatar;
        this.loginTime = System.currentTimeMillis();
    }

    public void updateProfile(String newNickname, String newAvatar) {
        if (newNickname != null && !newNickname.isBlank()) {
            this.nickname = newNickname;
        }
        if (newAvatar != null) {
            this.avatar = newAvatar;
        }
    }

    // ------------------------------------------------------------------ 好友

    public void clearFriends() {
        friends.clear();
    }

    public void putFriend(Friend friend) {
        if (friend != null && friend.friendUsername() != null && !friend.friendUsername().isEmpty()) {
            friends.put(friend.friendUsername(), friend);
        }
    }

    public void removeFriend(String friendUsername) {
        friends.remove(friendUsername);
    }

    public boolean isFriend(String friendUsername) {
        return friends.containsKey(friendUsername);
    }

    public Friend friend(String friendUsername) {
        return friends.get(friendUsername);
    }

    /** 好友列表快照，按「分组名 → 昵称」排序 */
    public List<Friend> friendList() {
        List<Friend> list = new ArrayList<>(friends.values());
        list.sort(Comparator.comparing(Friend::groupName).thenComparing(Friend::displayName));
        return list;
    }

    /** 好友当前所在的全部分组名（供下拉框使用，去重且保序） */
    public List<String> friendGroups() {
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (Friend friend : friendList()) {
            seen.put(friend.groupName(), Boolean.TRUE);
        }
        return new ArrayList<>(seen.keySet());
    }

    /** 按分组过滤好友；分组为空或「全部」时返回全部 */
    public List<Friend> friendListOf(String groupName) {
        if (groupName == null || groupName.isBlank() || "全部".equals(groupName)) {
            return friendList();
        }
        List<Friend> list = new ArrayList<>();
        for (Friend friend : friendList()) {
            if (groupName.equals(friend.groupName())) {
                list.add(friend);
            }
        }
        return list;
    }

    /** 好友资料的在线状态就地更新（收到 STATUS_PUSH 时调用） */
    public void updateFriendStatus(String friendUsername, String newStatus) {
        Friend friend = friends.get(friendUsername);
        if (friend == null) {
            return;
        }
        friends.put(friendUsername, new Friend(friend.id(), friend.userId(), friend.friendId(),
                friend.friendUsername(), friend.groupName(), friend.createdAt(),
                friend.friendNickname(), newStatus));
    }

    // ------------------------------------------------------------------ 群

    public void clearGroups() {
        groups.clear();
    }

    public void putGroup(ChatGroup group) {
        if (group != null) {
            groups.put(group.id(), group);
        }
    }

    public void removeGroup(long groupId) {
        groups.remove(groupId);
        groupMembers.remove(groupId);
    }

    public ChatGroup group(long groupId) {
        return groups.get(groupId);
    }

    public List<ChatGroup> groupList() {
        List<ChatGroup> list = new ArrayList<>(groups.values());
        list.sort(Comparator.comparing(ChatGroup::name));
        return list;
    }

    public void putMembers(long groupId, List<GroupMember> members) {
        groupMembers.put(groupId, new ArrayList<>(members));
    }

    public List<GroupMember> members(long groupId) {
        List<GroupMember> list = groupMembers.get(groupId);
        return list == null ? new ArrayList<>() : new ArrayList<>(list);
    }

    // ------------------------------------------------------------------ 会话记录

    /** 私聊会话键：两个用户名排序后拼接，保证 A→B 与 B→A 是同一个会话 */
    public String keyOfUser(String peer) {
        return "u:" + Message.conversationKey(username, peer);
    }

    public String keyOfGroup(long groupId) {
        return "g:" + groupId;
    }

    /** 会话键的统一入口：视图层拿到 ConversationTarget 后用它取键，不必自己拼字符串 */
    public String keyOf(ConversationTarget target) {
        return target.isGroup() ? keyOfGroup(target.groupId()) : keyOfUser(target.peer());
    }

    public List<Message> history(String key) {
        List<Message> list = histories.get(key);
        return list == null ? new ArrayList<>() : new ArrayList<>(list);
    }

    /** 替换整个会话（加载历史页时用），列表按时间升序保存便于直接渲染 */
    public void setHistory(String key, List<Message> newestFirst) {
        List<Message> list = new ArrayList<>(newestFirst);
        list.sort(Comparator.comparing(Message::createdAt));
        histories.put(key, list);
    }

    /** 把更早的一页合并到会话头部（「加载更早」按钮） */
    public void prependHistory(String key, List<Message> newerToOlder) {
        List<Message> existing = histories.computeIfAbsent(key, k -> new ArrayList<>());
        List<Message> merged = new ArrayList<>(newerToOlder);
        merged.addAll(existing);
        merged.sort(Comparator.comparing(Message::createdAt));
        // 去重：同一条消息可能既在历史页里、又在实时推送里出现过。
        // 有 id 的按 id 去重；本地回显（id 仍为 0）按「发送者 + 时间 + 内容」去重。
        Map<String, Message> unique = new LinkedHashMap<>();
        for (Message message : merged) {
            String dedupeKey = message.id() != 0
                    ? "id:" + message.id()
                    : "raw:" + message.fromUser() + "|" + message.createdAt() + "|" + message.content();
            unique.put(dedupeKey, message);
        }
        histories.put(key, new ArrayList<>(unique.values()));
    }

    public void appendHistory(String key, Message message) {
        List<Message> list = histories.computeIfAbsent(key, k -> new ArrayList<>());
        if (message.id() != 0) {
            for (Message existing : list) {
                if (existing.id() == message.id()) {
                    return;
                }
            }
        }
        list.add(message);
    }

    public void clearHistory(String key) {
        histories.remove(key);
    }

    // ------------------------------------------------------------------ 未读

    public void markUnread(String key) {
        unread.add(key);
    }

    public void clearUnread(String key) {
        unread.remove(key);
    }

    public boolean isUnread(String key) {
        return unread.contains(key);
    }

    public int unreadCount() {
        return unread.size();
    }

    public int lastHistoryTotal() {
        return lastHistoryTotal;
    }

    public int lastHistoryPages() {
        return lastHistoryPages;
    }

    public void setHistoryPaging(int total, int pages) {
        this.lastHistoryTotal = total;
        this.lastHistoryPages = pages;
    }
}
