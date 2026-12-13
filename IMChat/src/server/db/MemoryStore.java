package server.db;

import common.ChatGroup;
import common.FileTransfer;
import common.Friend;
import common.FriendRequest;
import common.GroupMember;
import common.Message;
import common.TimeUtil;
import common.User;
import common.UserStatus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内存兜底数据源：当 {@link db.DatabaseManager} 判定「无数据库」时，所有 DAO 改为读写这里。
 * <p>
 * <b>为什么值得写这么一层？</b>
 * 课程设计要在别人的机器上演示。如果服务端硬依赖 MySQL，那么「没装 MySQL / 口令不对 /
 * 驱动没放对位置」这三种情况都会导致程序完全无法启动——演示直接失败。
 * 有了内存兜底，这些情况下程序依然是一个完整可用的即时通讯系统，只是数据在退出后丢失。
 * 这比「先花十分钟装数据库」可靠得多。
 * <p>
 * 数据量说明：内存实现用于演示与小规模自测，所有查询都是「全表扫描 + 内存过滤」，
 * 这在课程场景（几十个用户、几百条消息）完全够用；生产实现必须走 SQL 索引，也就是
 * DAO 的主路径。
 * <p>
 * 线程安全：所有方法都加 {@code synchronized}。这不是偷懒——内存实现里「分页查询」
 * 与「插入」如果并发执行会出现 {@code ConcurrentModificationException}，
 * 而服务端是多线程的。用方法级同步换来的是「绝对不会崩」，代价可忽略（非热点路径）。
 */
public final class MemoryStore {

    private static final MemoryStore INSTANCE = new MemoryStore();

    private final Map<String, User> users = new LinkedHashMap<>();
    private final List<Friend> friends = new ArrayList<>();
    private final List<FriendRequest> requests = new ArrayList<>();
    private final Map<Long, ChatGroup> groups = new LinkedHashMap<>();
    private final List<GroupMember> members = new ArrayList<>();
    private final List<Message> messages = new ArrayList<>();
    private final List<FileTransfer> files = new ArrayList<>();

    private long userSeq;
    private long requestSeq;
    private long groupSeq;
    private long messageSeq;
    private long fileSeq;

    private MemoryStore() {
        seed();
    }

    public static MemoryStore getInstance() {
        return INSTANCE;
    }

    /** 预置与 {@code sql/schema.sql} 完全一致的示例数据，保证两种模式下界面表现相同 */
    private void seed() {
        users.clear();
        friends.clear();
        requests.clear();
        groups.clear();
        members.clear();
        messages.clear();
        files.clear();

        String hash = common.PasswordUtil.sha256Hex("123456");
        putUser(new User(1, "alice", hash, "爱丽丝", "", UserStatus.OFFLINE, "", "2026-09-01 09:00:00"));
        putUser(new User(2, "bob", hash, "鲍勃", "", UserStatus.OFFLINE, "", "2026-09-01 09:05:00"));
        putUser(new User(3, "carol", hash, "卡罗尔", "", UserStatus.OFFLINE, "", "2026-09-01 09:10:00"));
        putUser(new User(4, "david", hash, "大卫", "", UserStatus.OFFLINE, "", "2026-09-01 09:20:00"));
        userSeq = 100;

        addPair("alice", "bob", "同学", "2026-09-02 10:00:00");
        addPair("alice", "carol", "同学", "2026-09-02 10:05:00");
        addPair("bob", "carol", "我的好友", "2026-09-02 10:10:00");

        requests.add(new FriendRequest(1, "david", "alice", "同学你好，我是大卫，想加你为好友",
                FriendRequest.PENDING, "2026-09-03 14:00:00", "大卫"));
        requestSeq = 100;

        groups.put(1L, new ChatGroup(1, "Java课程设计交流群", 1, "爱丽丝",
                "本周五前提交课程设计报告与源码压缩包。", "2026-09-05 09:00:00", 3));
        members.add(new GroupMember(1, 1, "alice", "爱丽丝", GroupMember.OWNER, "2026-09-05 09:00:00"));
        members.add(new GroupMember(1, 2, "bob", "鲍勃", GroupMember.MEMBER, "2026-09-05 09:02:00"));
        members.add(new GroupMember(1, 3, "carol", "卡罗尔", GroupMember.MEMBER, "2026-09-05 09:03:00"));
        groupSeq = 100;

        messages.add(new Message(1, "alice", "bob", 0, "鲍勃，课程设计的选题你定了吗？", Message.TYPE_TEXT, true, true, "2026-09-10 09:00:00"));
        messages.add(new Message(2, "bob", "alice", 0, "我选了即时通讯系统，Socket 那套。", Message.TYPE_TEXT, true, true, "2026-09-10 09:01:20"));
        messages.add(new Message(3, "alice", "bob", 0, "巧了，我也想做这个，一起吧。", Message.TYPE_TEXT, true, true, "2026-09-10 09:02:40"));
        messages.add(new Message(4, "bob", "alice", 0, "好，我先把协议定下来，定长头加正文。", Message.TYPE_TEXT, true, true, "2026-09-10 09:04:00"));
        messages.add(new Message(5, "alice", "bob", 0, "一定要处理粘包，这个最容易出错。", Message.TYPE_TEXT, true, false, "2026-09-10 09:05:30"));
        messages.add(new Message(6, "alice", "", 1, "群公告已更新，大家看一下。", Message.TYPE_TEXT, true, true, "2026-09-11 10:00:00"));
        messages.add(new Message(7, "bob", "", 1, "收到。", Message.TYPE_TEXT, true, true, "2026-09-11 10:01:00"));
        messages.add(new Message(8, "carol", "", 1, "我今天把界面部分做完。", Message.TYPE_TEXT, true, false, "2026-09-11 10:02:00"));
        messageSeq = 1000;
        fileSeq = 1;
    }

    /** 恢复初始示例数据（自测或「重置演示数据」时用） */
    public synchronized void reset() {
        seed();
    }

    private void putUser(User user) {
        users.put(user.username(), user);
    }

    private void addPair(String a, String b, String groupName, String time) {
        friends.add(new Friend(nextFriendId(), idOf(a), idOf(b), b, groupName, time, nicknameOf(b), statusOf(b)));
        friends.add(new Friend(nextFriendId(), idOf(b), idOf(a), a, groupName, time, nicknameOf(a), statusOf(a)));
    }

    private long friendSeq;

    private long nextFriendId() {
        return ++friendSeq;
    }

    private long idOf(String username) {
        User user = users.get(username);
        return user == null ? 0 : user.id();
    }

    private String nicknameOf(String username) {
        User user = users.get(username);
        return user == null ? username : user.displayName();
    }

    private String statusOf(String username) {
        User user = users.get(username);
        return user == null ? UserStatus.OFFLINE : user.status();
    }

    // ------------------------------------------------------------------ 用户

    public synchronized User userByName(String username) {
        return users.get(username);
    }

    public synchronized User userById(long id) {
        for (User user : users.values()) {
            if (user.id() == id) {
                return user;
            }
        }
        return null;
    }

    public synchronized boolean userExists(String username) {
        return users.containsKey(username);
    }

    public synchronized User insertUser(String username, String passwordHash, String nickname) {
        if (users.containsKey(username)) {
            return null;
        }
        long id = ++userSeq;
        User user = new User(id, username, passwordHash,
                nickname == null || nickname.isBlank() ? username : nickname,
                "", UserStatus.OFFLINE, "", TimeUtil.now());
        putUser(user);
        return user;
    }

    public synchronized boolean updateStatus(String username, String status) {
        User user = users.get(username);
        if (user == null) {
            return false;
        }
        putUser(user.withStatus(status));
        return true;
    }

    public synchronized boolean updateProfile(String username, String nickname, String avatar) {
        User user = users.get(username);
        if (user == null) {
            return false;
        }
        putUser(user.withProfile(
                nickname == null || nickname.isBlank() ? user.nickname() : nickname,
                avatar == null ? user.avatarPath() : avatar));
        return true;
    }

    public synchronized boolean touchLastLogin(String username) {
        User user = users.get(username);
        if (user == null) {
            return false;
        }
        putUser(new User(user.id(), user.username(), user.passwordHash(), user.nickname(),
                user.avatarPath(), user.status(), TimeUtil.now(), user.createdAt()));
        return true;
    }

    /** 关键字搜索：匹配用户名或昵称，排除自己 */
    public synchronized List<User> searchUsers(String keyword, String excludeUsername, int limit) {
        List<User> result = new ArrayList<>();
        String needle = keyword == null ? "" : keyword.trim().toLowerCase();
        for (User user : users.values()) {
            if (user.username().equals(excludeUsername)) {
                continue;
            }
            if (needle.isEmpty()
                    || user.username().toLowerCase().contains(needle)
                    || user.displayName().toLowerCase().contains(needle)) {
                result.add(user);
                if (result.size() >= limit) {
                    break;
                }
            }
        }
        return result;
    }

    public synchronized int userCount() {
        return users.size();
    }

    // ------------------------------------------------------------------ 好友

    public synchronized List<Friend> friendsOf(String username) {
        long userId = idOf(username);
        List<Friend> result = new ArrayList<>();
        for (Friend friend : friends) {
            if (friend.userId() == userId) {
                // 昵称与状态实时取自用户表：内存模式没有独立的在线状态存储
                result.add(new Friend(friend.id(), friend.userId(), friend.friendId(),
                        friend.friendUsername(), friend.groupName(), friend.createdAt(),
                        nicknameOf(friend.friendUsername()), statusOf(friend.friendUsername())));
            }
        }
        result.sort(Comparator.comparing(Friend::groupName).thenComparing(Friend::displayName));
        return result;
    }

    private String usernameById(long id) {
        for (User user : users.values()) {
            if (user.id() == id) {
                return user.username();
            }
        }
        return "";
    }

    public synchronized boolean relationExists(String user, String friend) {
        long userId = idOf(user);
        long friendId = idOf(friend);
        for (Friend relation : friends) {
            if (relation.userId() == userId && relation.friendId() == friendId) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean deletePair(String a, String b) {
        long idA = idOf(a);
        long idB = idOf(b);
        return friends.removeIf(relation -> (relation.userId() == idA && relation.friendId() == idB)
                || (relation.userId() == idB && relation.friendId() == idA));
    }

    public synchronized boolean updateFriendGroup(String user, String friend, String groupName) {
        long userId = idOf(user);
        String friendUsername = friend;
        for (int i = 0; i < friends.size(); i++) {
            Friend relation = friends.get(i);
            if (relation.userId() == userId && relation.friendUsername().equals(friendUsername)) {
                friends.set(i, new Friend(relation.id(), relation.userId(), relation.friendId(),
                        relation.friendUsername(), groupName, relation.createdAt(),
                        relation.friendNickname(), relation.friendStatus()));
                return true;
            }
        }
        return false;
    }

    public synchronized boolean addFriendPair(String a, String b, String groupName) {        if (relationExists(a, b)) {
            return false;
        }
        String name = groupName == null || groupName.isBlank() ? Friend.DEFAULT_GROUP : groupName;
        addPair(a, b, name, TimeUtil.now());
        return true;
    }

    /** 好友关系总条数（双向计数，仅用于统计展示） */
    public synchronized int friendCount() {
        return friends.size();
    }

    public synchronized List<FriendRequest> pendingRequests(String toUser) {
        List<FriendRequest> result = new ArrayList<>();
        for (FriendRequest request : requests) {
            if (request.toUser().equals(toUser) && request.isPending()) {
                result.add(new FriendRequest(request.id(), request.fromUser(), request.toUser(),
                        request.message(), request.status(), request.createdAt(),
                        nicknameOf(request.fromUser())));
            }
        }
        return result;
    }

    public synchronized boolean hasPending(String from, String to) {
        for (FriendRequest request : requests) {
            if (request.fromUser().equals(from) && request.toUser().equals(to) && request.isPending()) {
                return true;
            }
        }
        return false;
    }

    public synchronized FriendRequest createRequest(String from, String to, String message) {
        if (hasPending(from, to)) {
            return null;
        }
        FriendRequest request = new FriendRequest(++requestSeq, from, to,
                message == null ? "" : message, FriendRequest.PENDING, TimeUtil.now(), nicknameOf(from));
        requests.add(request);
        return request;
    }

    public synchronized FriendRequest requestById(long id) {
        for (FriendRequest request : requests) {
            if (request.id() == id) {
                return request;
            }
        }
        return null;
    }

    public synchronized boolean updateRequestStatus(long id, String status) {
        for (int i = 0; i < requests.size(); i++) {
            FriendRequest request = requests.get(i);
            if (request.id() == id) {
                requests.set(i, new FriendRequest(request.id(), request.fromUser(), request.toUser(),
                        request.message(), status, request.createdAt(), request.fromNickname()));
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 群组

    public synchronized ChatGroup createGroup(String name, String ownerUsername, String announcement) {
        long ownerId = idOf(ownerUsername);
        if (ownerId == 0) {
            return null;
        }
        long id = ++groupSeq;
        ChatGroup group = new ChatGroup(id, name, ownerId, nicknameOf(ownerUsername),
                announcement == null ? "" : announcement, TimeUtil.now(), 1);
        groups.put(id, group);
        members.add(new GroupMember(id, ownerId, ownerUsername, nicknameOf(ownerUsername),
                GroupMember.OWNER, TimeUtil.now()));
        return group;
    }

    public synchronized List<ChatGroup> groupsOf(String username) {
        long userId = idOf(username);
        List<ChatGroup> result = new ArrayList<>();
        for (GroupMember member : members) {
            if (member.userId() == userId) {
                ChatGroup group = groups.get(member.groupId());
                if (group != null) {
                    result.add(new ChatGroup(group.id(), group.name(), group.ownerId(), group.ownerName(),
                            group.announcement(), group.createdAt(), membersOf(group.id()).size()));
                }
            }
        }
        result.sort(Comparator.comparing(ChatGroup::name));
        return result;
    }

    public synchronized List<GroupMember> membersOf(long groupId) {
        List<GroupMember> result = new ArrayList<>();
        for (GroupMember member : members) {
            if (member.groupId() == groupId) {
                result.add(new GroupMember(member.groupId(), member.userId(), member.username(),
                        nicknameOf(member.username()), member.role(), member.joinedAt()));
            }
        }
        result.sort(Comparator.comparing(GroupMember::isOwner).reversed().thenComparing(GroupMember::displayName));
        return result;
    }

    public synchronized boolean addMember(long groupId, String username) {
        long userId = idOf(username);
        if (userId == 0 || isMember(groupId, username)) {
            return false;
        }
        members.add(new GroupMember(groupId, userId, username, nicknameOf(username),
                GroupMember.MEMBER, TimeUtil.now()));
        return true;
    }

    public synchronized boolean removeMember(long groupId, String username) {
        long userId = idOf(username);
        return members.removeIf(member -> member.groupId() == groupId && member.userId() == userId);
    }

    public synchronized boolean updateAnnouncement(long groupId, String announcement) {
        ChatGroup group = groups.get(groupId);
        if (group == null) {
            return false;
        }
        groups.put(groupId, new ChatGroup(group.id(), group.name(), group.ownerId(), group.ownerName(),
                announcement == null ? "" : announcement, group.createdAt(), group.memberCount()));
        return true;
    }

    public synchronized ChatGroup groupById(long groupId) {
        return groups.get(groupId);
    }

    public synchronized boolean isMember(long groupId, String username) {
        long userId = idOf(username);
        for (GroupMember member : members) {
            if (member.groupId() == groupId && member.userId() == userId) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean isOwner(long groupId, String username) {
        long userId = idOf(username);
        for (GroupMember member : members) {
            if (member.groupId() == groupId && member.userId() == userId && member.isOwner()) {
                return true;
            }
        }
        return false;
    }

    public synchronized List<String> memberUsernames(long groupId) {
        List<String> result = new ArrayList<>();
        for (GroupMember member : members) {
            if (member.groupId() == groupId) {
                result.add(member.username());
            }
        }
        return result;
    }

    public synchronized int groupCount() {
        return groups.size();
    }

    // ------------------------------------------------------------------ 消息

    public synchronized Message insertMessage(Message message) {
        Message stored = new Message(++messageSeq, message.fromUser(), message.toUser(), message.groupId(),
                message.content(), message.msgType(), message.delivered(), message.read(),
                TimeUtil.isBlank(message.createdAt()) ? TimeUtil.now() : message.createdAt());
        messages.add(stored);
        return stored;
    }

    /** 单聊会话（双向），page 从 1 开始，按时间倒序取（最新的在前） */
    public synchronized List<Message> conversation(String userA, String userB, int page, int pageSize) {
        List<Message> all = new ArrayList<>();
        for (Message message : messages) {
            if (message.groupId() > 0) {
                continue;
            }
            boolean forward = message.fromUser().equals(userA) && message.toUser().equals(userB);
            boolean backward = message.fromUser().equals(userB) && message.toUser().equals(userA);
            if (forward || backward) {
                all.add(message);
            }
        }
        all.sort(Comparator.comparing(Message::createdAt).reversed());
        return common.Pager.slice(all, page, pageSize);
    }

    public synchronized long countConversation(String userA, String userB) {
        long count = 0;
        for (Message message : messages) {
            if (message.groupId() > 0) {
                continue;
            }
            boolean forward = message.fromUser().equals(userA) && message.toUser().equals(userB);
            boolean backward = message.fromUser().equals(userB) && message.toUser().equals(userA);
            if (forward || backward) {
                count++;
            }
        }
        return count;
    }

    public synchronized List<Message> groupConversation(long groupId, int page, int pageSize) {
        List<Message> all = new ArrayList<>();
        for (Message message : messages) {
            if (message.groupId() == groupId) {
                all.add(message);
            }
        }
        all.sort(Comparator.comparing(Message::createdAt).reversed());
        return common.Pager.slice(all, page, pageSize);
    }

    public synchronized long countGroupConversation(long groupId) {
        long count = 0;
        for (Message message : messages) {
            if (message.groupId() == groupId) {
                count++;
            }
        }
        return count;
    }

    /** 关键字 + 时间范围检索 */
    public synchronized List<Message> search(String userA, String userB, String keyword,
                                             String from, String to, int limit) {
        List<Message> result = new ArrayList<>();
        String needle = keyword == null ? "" : keyword.trim().toLowerCase();
        for (Message message : messages) {
            if (message.groupId() > 0) {
                continue;
            }
            boolean forward = message.fromUser().equals(userA) && message.toUser().equals(userB);
            boolean backward = message.fromUser().equals(userB) && message.toUser().equals(userA);
            if (!forward && !backward) {
                continue;
            }
            if (!needle.isEmpty() && !message.content().toLowerCase().contains(needle)) {
                continue;
            }
            if (!TimeUtil.inRange(message.createdAt(), from, to)) {
                continue;
            }
            result.add(message);
            if (result.size() >= limit) {
                break;
            }
        }
        result.sort(Comparator.comparing(Message::createdAt).reversed());
        return result;
    }

    /** 全库检索：我参与过的所有会话（单聊 + 我所在群）里匹配关键字的消息 */
    public synchronized List<Message> searchForUser(String username, String keyword,
                                                    String from, String to, int limit) {
        List<Message> result = new ArrayList<>();
        String needle = keyword == null ? "" : keyword.trim().toLowerCase();
        List<Long> myGroups = new ArrayList<>();
        long userId = idOf(username);
        for (GroupMember member : members) {
            if (member.userId() == userId) {
                myGroups.add(member.groupId());
            }
        }
        for (Message message : messages) {
            boolean mine = message.fromUser().equals(username) || message.toUser().equals(username);
            boolean inMyGroup = message.groupId() > 0 && myGroups.contains(message.groupId());
            if (!mine && !inMyGroup) {
                continue;
            }
            if (!needle.isEmpty() && !message.content().toLowerCase().contains(needle)) {
                continue;
            }
            if (!TimeUtil.inRange(message.createdAt(), from, to)) {
                continue;
            }
            result.add(message);
            if (result.size() >= limit) {
                break;
            }
        }
        result.sort(Comparator.comparing(Message::createdAt).reversed());
        return result;
    }

    /** 会话检索命中的总条数 */
    public synchronized long countSearch(String userA, String userB, String keyword, String from, String to) {
        return search(userA, userB, keyword, from, to, Integer.MAX_VALUE).size();
    }

    /** 群会话的检索分页（新→旧） */
    public synchronized List<Message> searchGroup(long groupId, String keyword, String from, String to,
                                                 int page, int pageSize) {
        return common.Pager.slice(filterGroup(groupId, keyword, from, to), page, pageSize);
    }

    public synchronized long countGroupSearch(long groupId, String keyword, String from, String to) {
        return filterGroup(groupId, keyword, from, to).size();
    }

    private List<Message> filterGroup(long groupId, String keyword, String from, String to) {
        List<Message> all = new ArrayList<>();
        String needle = keyword == null ? "" : keyword.trim().toLowerCase();
        for (Message message : messages) {
            if (message.groupId() != groupId) {
                continue;
            }
            if (!needle.isEmpty() && !message.content().toLowerCase().contains(needle)) {
                continue;
            }
            if (!TimeUtil.inRange(message.createdAt(), from, to)) {
                continue;
            }
            all.add(message);
        }
        all.sort(Comparator.comparing(Message::createdAt).reversed());
        return all;
    }

    /** 待补发的离线单聊消息（投递失败的） */
    public synchronized List<Message> undeliveredFor(String username) {
        List<Message> result = new ArrayList<>();
        for (Message message : messages) {
            if (message.groupId() == 0 && message.toUser().equals(username) && !message.delivered()) {
                result.add(message);
            }
        }
        result.sort(Comparator.comparing(Message::createdAt));
        return result;
    }

    public synchronized boolean markDelivered(long messageId) {
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (message.id() == messageId) {
                messages.set(i, new Message(message.id(), message.fromUser(), message.toUser(),
                        message.groupId(), message.content(), message.msgType(), true,
                        message.read(), message.createdAt()));
                return true;
            }
        }
        return false;
    }

    public synchronized int markAllDelivered(String username) {
        int count = 0;
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (message.groupId() == 0 && message.toUser().equals(username) && !message.delivered()) {
                messages.set(i, new Message(message.id(), message.fromUser(), message.toUser(),
                        message.groupId(), message.content(), message.msgType(), true,
                        message.read(), message.createdAt()));
                count++;
            }
        }
        return count;
    }

    public synchronized boolean markRead(long messageId) {
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (message.id() == messageId) {
                messages.set(i, new Message(message.id(), message.fromUser(), message.toUser(),
                        message.groupId(), message.content(), message.msgType(),
                        message.delivered(), true, message.createdAt()));
                return true;
            }
        }
        return false;
    }

    /** 把某人收到的全部未读消息标记已读，返回影响条数 */
    public synchronized int markAllRead(String username) {
        int count = 0;
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (message.groupId() == 0 && message.toUser().equals(username) && !message.read()) {
                messages.set(i, new Message(message.id(), message.fromUser(), message.toUser(),
                        message.groupId(), message.content(), message.msgType(), true, true,
                        message.createdAt()));
                count++;
            }
        }
        return count;
    }

    /** 把「我收到的、来自 peer 的消息」全部标记已读，返回影响条数 */    public synchronized int markConversationRead(String me, String peer) {
        int count = 0;
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (message.groupId() == 0 && message.toUser().equals(me)
                    && message.fromUser().equals(peer) && !message.read()) {
                messages.set(i, new Message(message.id(), message.fromUser(), message.toUser(),
                        message.groupId(), message.content(), message.msgType(),
                        message.delivered(), true, message.createdAt()));
                count++;
            }
        }
        return count;
    }

    public synchronized long messageCount() {
        return messages.size();
    }

    public synchronized List<Message> allMessages() {
        return new ArrayList<>(messages);
    }

    // ------------------------------------------------------------------ 文件

    public synchronized FileTransfer insertFile(FileTransfer transfer) {
        FileTransfer stored = new FileTransfer(++fileSeq, transfer.fromUser(), transfer.toUser(),
                transfer.fileName(), transfer.fileSize(), transfer.savedPath(),
                TimeUtil.isBlank(transfer.createdAt()) ? TimeUtil.now() : transfer.createdAt());
        files.add(stored);
        return stored;
    }

    public synchronized List<FileTransfer> filesOf(String username, int limit) {
        List<FileTransfer> result = new ArrayList<>();
        for (int i = files.size() - 1; i >= 0 && result.size() < limit; i--) {
            FileTransfer transfer = files.get(i);
            if (transfer.fromUser().equals(username) || transfer.toUser().equals(username)) {
                result.add(transfer);
            }
        }
        return result;
    }
}
