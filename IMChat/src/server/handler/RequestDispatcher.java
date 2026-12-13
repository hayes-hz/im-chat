package server.handler;

import common.ChatGroup;
import common.Codec;
import common.Frame;
import common.Friend;
import common.FriendRequest;
import common.GroupMember;
import common.Message;
import common.MessageType;
import common.OfflineQueue;
import common.Pager;
import common.PasswordUtil;
import common.TimeUtil;
import common.User;
import common.UserStatus;
import server.db.FriendDao;
import server.db.GroupDao;
import server.db.MessageDao;
import server.db.UserDao;
import server.net.FileTransferHandler;
import server.session.ClientSession;
import server.session.SessionRegistry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 业务分发器：服务端的「大脑」，把一条协议帧翻译成一次业务动作。
 * <p>
 * <b>为什么集中在一个类而不是每个功能一个 Handler 类？</b>
 * 所有请求都共用同一套上下文（会话表、五个 DAO、离线队列、文件处理器），
 * 拆成十几个小类后，每个类都要重复持有这些依赖，构造与装配成本反而更高，
 * 而单条业务逻辑大多只有十几行。集中式分发 + 清晰的分节注释，
 * 在这个规模下可读性更好；若功能继续膨胀，再按 {@code 用户/好友/消息/群组} 拆包也不难，
 * 因为分发入口始终只有 {@link #dispatch} 一处。
 * <p>
 * <b>异常兜底</b>：整个分发用 try/catch 包住。任何业务异常都只回一条 ERROR_RESP
 * 并继续服务，绝不因为「某个用户发了一条脏数据」把连接打断——这是 IM 服务端的底线要求。
 * <p>
 * <b>列表类响应的帧格式约定</b>（好友/群/成员/检索结果共用）：
 * <pre>
 *   首帧  begin=1&amp;total=N(可选附加字段)   → 客户端清空旧数据
 *   中间帧 每项一帧                        → 客户端追加
 *   末帧  end=1                            → 客户端刷新界面
 * </pre>
 * 之所以不用「一帧塞 N 项」，是因为 {@link Codec} 的键值表要求 key 唯一，
 * 表达数组就必须造出 {@code item0_xxx, item1_xxx} 这种人造键或嵌套编码；
 * 分帧发送更直白，且天然支持大列表与进度提示。
 */
public final class RequestDispatcher {

    /** 用户名合法长度 */
    private static final int USERNAME_MIN = 3;
    private static final int USERNAME_MAX = 20;

    private final SessionRegistry registry;
    private final UserDao userDao = new UserDao();
    private final FriendDao friendDao = new FriendDao();
    private final GroupDao groupDao = new GroupDao();
    private final MessageDao messageDao = new MessageDao();
    private final FileTransferHandler fileHandler = new FileTransferHandler();
    private final OfflineQueue offlineQueue = new OfflineQueue();

    public RequestDispatcher(SessionRegistry registry) {
        this.registry = registry;
    }

    public SessionRegistry registry() {
        return registry;
    }

    public OfflineQueue offlineQueue() {
        return offlineQueue;
    }

    /**
     * 单条请求的入口。
     * <p>
     * 用 switch 表达式按类型分发。未知类型（{@link MessageType#UNKNOWN}）走 default 分支
     * 回一条错误应答——这样「客户端比服务端版本新」时表现为一条可读的提示，
     * 而不是连接静默失败。
     */
    public void dispatch(ClientSession session, Frame frame) {
        MessageType type = frame.messageType();
        Map<String, String> fields = frame.fields();
        try {
            switch (type) {
                case LOGIN_REQ -> handleLogin(session, fields);
                case REGISTER_REQ -> handleRegister(session, fields);
                case LOGOUT_REQ -> handleLogout(session);
                case HEARTBEAT -> handleHeartbeat(session);
                case USER_UPDATE_REQ -> handleUserUpdate(session, fields);
                case STATUS_REQ -> handleStatusChange(session, fields);

                case FRIEND_LIST_REQ -> handleFriendList(session);
                case USER_SEARCH_REQ -> handleUserSearch(session, fields);
                case FRIEND_ADD_REQ -> handleFriendAdd(session, fields);
                case FRIEND_HANDLE_REQ -> handleFriendHandle(session, fields);
                case FRIEND_DELETE_REQ -> handleFriendDelete(session, fields);
                case FRIEND_GROUP_REQ -> handleFriendGroup(session, fields);

                case CHAT_SEND_REQ -> handleChatSend(session, fields);
                case READ_ACK_REQ -> handleReadAck(session, fields);

                case GROUP_CREATE_REQ -> handleGroupCreate(session, fields);
                case GROUP_LIST_REQ -> handleGroupList(session);
                case GROUP_MEMBER_REQ -> handleGroupMembers(session, fields);
                case GROUP_INVITE_REQ -> handleGroupInvite(session, fields);
                case GROUP_REMOVE_REQ -> handleGroupRemove(session, fields);
                case GROUP_ANNOUNCE_REQ -> handleGroupAnnounce(session, fields);
                case GROUP_MSG_REQ -> handleGroupMessage(session, fields);

                case FILE_SEND_REQ -> handleFileSend(session, fields);
                case HISTORY_REQ -> handleHistory(session, fields);

                default -> error(session, "不支持的请求类型：" + type + "(" + frame.type() + ")");
            }
        } catch (RuntimeException e) {
            System.out.println("[服务端] 处理 " + type + " 时异常：" + e);
            error(session, "服务器处理请求时出错：" + e.getMessage());
        }
    }

    // ================================================================== 账号

    private void handleLogin(ClientSession session, Map<String, String> fields) {
        String username = Codec.get(fields, "username", "").trim();
        String password = Codec.get(fields, "password", "");
        Map<String, String> response = new LinkedHashMap<>();
        response.put("username", username);

        if (username.isEmpty() || password.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "用户名与密码不能为空");
            session.send(MessageType.LOGIN_RESP, response);
            return;
        }

        Optional<User> found = userDao.findByUsername(username);
        if (found.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "用户不存在，请先注册");
            session.send(MessageType.LOGIN_RESP, response);
            return;
        }
        User user = found.get();
        if (!PasswordUtil.matches(password, user.passwordHash())) {
            response.put("ok", "0");
            response.put("message", "密码错误");
            session.send(MessageType.LOGIN_RESP, response);
            return;
        }

        // 重复登录踢下线：attach 返回上一个会话，它就是被顶掉的那个
        ClientSession previous = registry.attach(username, session);
        if (previous != null && previous != session) {
            Map<String, String> kick = Frame.newFields();
            kick.put("reason", "您的账号在另一处登录，当前连接已断开");
            previous.send(MessageType.KICK_OUT_PUSH, kick);
            previous.close();
            registry.detach(previous);
            System.out.println("[服务端] " + username + " 重复登录，旧连接已被顶下线");
        }

        userDao.updateStatus(username, UserStatus.ONLINE);
        userDao.touchLastLogin(username);

        response.put("ok", "1");
        response.put("message", "登录成功");
        response.put("nickname", user.displayName());
        response.put("avatar", user.avatarPath());
        response.put("status", UserStatus.ONLINE);
        response.put("serverTime", TimeUtil.now());
        session.send(MessageType.LOGIN_RESP, response);

        System.out.println("[服务端] " + username + " 登录成功，" + registry.describe());

        pushPendingFriendRequests(username);
        pushOfflineMessages(session, username);
        pushStatusToFriends(username, UserStatus.ONLINE);
    }

    private void handleRegister(ClientSession session, Map<String, String> fields) {
        String username = Codec.get(fields, "username", "").trim();
        String password = Codec.get(fields, "password", "");
        String nickname = Codec.get(fields, "nickname", "").trim();

        Map<String, String> response = new LinkedHashMap<>();
        String invalid = validateRegistration(username, password);
        if (invalid != null) {
            response.put("ok", "0");
            response.put("message", invalid);
            session.send(MessageType.REGISTER_RESP, response);
            return;
        }
        if (userDao.existsUsername(username)) {
            response.put("ok", "0");
            response.put("message", "用户名已被占用，换一个吧");
            session.send(MessageType.REGISTER_RESP, response);
            return;
        }
        Optional<User> created = userDao.insert(username, PasswordUtil.sha256Hex(password),
                nickname.isEmpty() ? username : nickname);
        if (created.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "注册失败，请稍后重试");
            session.send(MessageType.REGISTER_RESP, response);
            return;
        }
        response.put("ok", "1");
        response.put("message", "注册成功，请登录");
        response.put("username", username);
        session.send(MessageType.REGISTER_RESP, response);
        System.out.println("[服务端] 新用户注册：" + username);
    }

    /** 用户名与口令的合法性校验，返回 null 表示通过 */
    private static String validateRegistration(String username, String password) {
        if (username.isEmpty() || password.isEmpty()) {
            return "用户名与密码不能为空";
        }
        if (username.length() < USERNAME_MIN || username.length() > USERNAME_MAX) {
            return "用户名长度需为 " + USERNAME_MIN + "~" + USERNAME_MAX + " 个字符";
        }
        if (!username.matches("[A-Za-z0-9_]+")) {
            return "用户名只能包含字母、数字与下划线";
        }
        if (PasswordUtil.isWeak(password)) {
            return "密码至少 6 位";
        }
        return null;
    }

    private void handleLogout(ClientSession session) {
        if (!session.isLoggedIn()) {
            return;
        }
        String username = session.username();
        userDao.updateStatus(username, UserStatus.OFFLINE);
        registry.detach(session);
        session.unbindUser();
        pushStatusToFriends(username, UserStatus.OFFLINE);
        System.out.println("[服务端] " + username + " 已登出，" + registry.describe());
    }

    private void handleHeartbeat(ClientSession session) {
        Map<String, String> fields = Frame.newFields();
        fields.put("serverTime", TimeUtil.now());
        fields.put("online", String.valueOf(registry.onlineCount()));
        session.send(MessageType.HEARTBEAT_ACK, fields);
    }

    private void handleUserUpdate(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String username = session.username();
        String nickname = Codec.get(fields, "nickname", "").trim();
        String avatar = Codec.get(fields, "avatar", "");
        boolean updated = userDao.updateProfile(username, nickname, avatar);

        Map<String, String> response = new LinkedHashMap<>();
        response.put("ok", updated ? "1" : "0");
        response.put("username", username);
        response.put("nickname", nickname.isEmpty() ? username : nickname);
        response.put("avatar", avatar);
        session.send(MessageType.USER_UPDATE_RESP, response);
        // 资料变了，好友列表里的昵称也要跟着更新
        pushFriendListChangedToFriends(username);
    }

    private void handleStatusChange(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String username = session.username();
        String status = Codec.get(fields, "status", UserStatus.ONLINE);
        session.setStatus(status);
        userDao.updateStatus(username, status);
        pushStatusToFriends(username, status);

        Map<String, String> response = Frame.newFields();
        response.put("username", username);
        response.put("status", status);
        response.put("self", "1");
        session.send(MessageType.STATUS_PUSH, response);
    }

    // ================================================================== 好友

    private void handleFriendList(ClientSession session) {
        if (!requireLogin(session)) {
            return;
        }
        List<Friend> friends = friendDao.listByUser(session.username());
        List<Map<String, String>> items = new ArrayList<>();
        for (Friend friend : friends) {
            Map<String, String> item = friend.toFields();
            // 在线状态以会话表为准：数据库里的 status 可能因为异常退出而过期
            item.put("status", registry.isOnline(friend.friendUsername())
                    ? UserStatus.ONLINE : UserStatus.OFFLINE);
            items.add(item);
        }
        Map<String, String> header = Frame.newFields();
        header.put("owner", session.username());
        sendList(session, MessageType.FRIEND_LIST_RESP, items, header);
    }

    private void handleUserSearch(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String keyword = Codec.get(fields, "keyword", "").trim();
        List<User> users = userDao.search(keyword, session.username(), 30);
        List<Map<String, String>> items = new ArrayList<>();
        for (User user : users) {
            Map<String, String> item = user.toFields();
            item.put("isFriend", Codec.bool(friendDao.existsRelation(session.username(), user.username())));
            item.put("online", Codec.bool(registry.isOnline(user.username())));
            items.add(item);
        }
        Map<String, String> header = Frame.newFields();
        header.put("keyword", keyword);
        sendList(session, MessageType.USER_SEARCH_RESP, items, header);
    }

    private void handleFriendAdd(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        String target = Codec.get(fields, "to", "").trim();
        String message = Codec.get(fields, "message", "");
        Map<String, String> response = new LinkedHashMap<>();
        response.put("to", target);

        if (target.isEmpty() || target.equals(me)) {
            response.put("ok", "0");
            response.put("message", "不能添加自己为好友");
            session.send(MessageType.FRIEND_ADD_RESP, response);
            return;
        }
        if (userDao.findByUsername(target).isEmpty()) {
            response.put("ok", "0");
            response.put("message", "该用户不存在");
            session.send(MessageType.FRIEND_ADD_RESP, response);
            return;
        }
        if (friendDao.existsRelation(me, target)) {
            response.put("ok", "0");
            response.put("message", target + " 已经是你的好友了");
            session.send(MessageType.FRIEND_ADD_RESP, response);
            return;
        }
        Optional<FriendRequest> request = friendDao.createRequest(me, target, message);
        if (request.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "已有一条待处理的申请，请等待对方回应");
            session.send(MessageType.FRIEND_ADD_RESP, response);
            return;
        }
        response.put("ok", "1");
        response.put("message", "好友申请已发送");
        session.send(MessageType.FRIEND_ADD_RESP, response);

        // 对方若在线，实时推送申请
        if (registry.isOnline(target)) {
            Map<String, String> push = request.get().toFields();
            push.put("to", target);
            registry.sendTo(target, Frame.of(MessageType.FRIEND_REQUEST_PUSH, push));
        }
    }

    private void handleFriendHandle(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        long requestId = Codec.getLong(fields, "requestId", 0);
        boolean accept = Codec.getBool(fields, "accept", false);

        Map<String, String> response = new LinkedHashMap<>();
        response.put("requestId", String.valueOf(requestId));
        response.put("accept", Codec.bool(accept));

        Optional<FriendRequest> found = friendDao.findRequest(requestId);
        if (found.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "申请不存在或已被处理");
            session.send(MessageType.FRIEND_HANDLE_RESP, response);
            return;
        }
        FriendRequest request = found.get();
        // 越权校验：只有被申请人本人有权处理
        if (!request.toUser().equals(me)) {
            response.put("ok", "0");
            response.put("message", "无权处理该申请");
            session.send(MessageType.FRIEND_HANDLE_RESP, response);
            return;
        }
        if (!request.isPending()) {
            response.put("ok", "0");
            response.put("message", "该申请已处理过");
            session.send(MessageType.FRIEND_HANDLE_RESP, response);
            return;
        }

        friendDao.updateRequestStatus(requestId, accept ? FriendRequest.ACCEPTED : FriendRequest.REJECTED);
        if (accept) {
            friendDao.addPair(request.fromUser(), me, Friend.DEFAULT_GROUP);
        }
        response.put("ok", "1");
        response.put("message", accept ? "已同意好友申请" : "已拒绝好友申请");
        response.put("from", request.fromUser());
        session.send(MessageType.FRIEND_HANDLE_RESP, response);

        // 申请人若在线，通知结果并让双方刷新好友列表
        if (registry.isOnline(request.fromUser())) {
            Map<String, String> notify = Frame.newFields();
            notify.put("result", accept ? "ACCEPTED" : "REJECTED");
            notify.put("from", me);
            notify.put("message", (accept ? "对方同意了你的好友申请：" : "对方拒绝了你的好友申请：") + me);
            registry.sendTo(request.fromUser(), Frame.of(MessageType.FRIEND_HANDLE_RESP, notify));
            registry.sendTo(request.fromUser(), Frame.of(MessageType.FRIEND_LIST_CHANGED_PUSH, Map.of("reason", "friend-added")));
        }
        session.send(MessageType.FRIEND_LIST_CHANGED_PUSH, Map.of("reason", "friend-added"));
    }

    private void handleFriendDelete(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        String target = Codec.get(fields, "friend", "").trim();
        boolean removed = friendDao.deletePair(me, target);

        Map<String, String> response = new LinkedHashMap<>();
        response.put("ok", removed ? "1" : "0");
        response.put("friend", target);
        response.put("message", removed ? "已删除好友 " + target : "删除失败：你们不是好友");
        session.send(MessageType.FRIEND_DELETE_RESP, response);

        if (removed) {
            session.send(MessageType.FRIEND_LIST_CHANGED_PUSH, Map.of("reason", "friend-deleted"));
            if (registry.isOnline(target)) {
                Map<String, String> push = Frame.newFields();
                push.put("reason", "friend-deleted");
                push.put("friend", me);
                registry.sendTo(target, Frame.of(MessageType.FRIEND_LIST_CHANGED_PUSH, push));
            }
        }
    }

    /** 修改某个好友所在的分组（好友分组是「我这一侧」的属性，不影响对方的列表） */
    private void handleFriendGroup(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        String friend = Codec.get(fields, "friend", "").trim();
        String group = Codec.get(fields, "group", "").trim();
        Map<String, String> response = Frame.newFields();
        response.put("friend", friend);
        response.put("group", group);

        if (friend.isEmpty() || group.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "好友与分组名都不能为空");
            session.send(MessageType.FRIEND_GROUP_RESP, response);
            return;
        }
        if (!friendDao.existsRelation(me, friend)) {
            response.put("ok", "0");
            response.put("message", friend + " 不是你的好友");
            session.send(MessageType.FRIEND_GROUP_RESP, response);
            return;
        }
        boolean updated = friendDao.updateGroup(me, friend, group);
        response.put("ok", Codec.bool(updated));
        response.put("message", updated ? "已把 " + friend + " 移到分组「" + group + "」" : "修改分组失败");
        session.send(MessageType.FRIEND_GROUP_RESP, response);
        session.send(MessageType.FRIEND_LIST_CHANGED_PUSH, Map.of("reason", "group-changed"));
    }

    // ================================================================== 单聊
    /**
     * 发送单聊消息。
     * <p>
     * 三步走，顺序不能换：
     * <ol>
     *   <li><b>先落库</b>——保证「对方不在线也绝不会丢」；</li>
     *   <li><b>再投递</b>——在线就直接推送，投递成功才把 is_delivered 置 1；</li>
     *   <li><b>回执给发送方</b>——带上消息 id 与入库时间，界面可据此显示「已送达 / 未送达」。</li>
     * </ol>
     * 只有「落库失败」（无数据库且内存写入也失败）时才动用内存离线队列，
     * 并且队列里的帧不会与库里的记录重复补发——避免上线时收到重复消息。
     */
    private void handleChatSend(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        String to = Codec.get(fields, "to", "").trim();
        String content = Codec.get(fields, "content", "");
        String msgType = Codec.get(fields, "type", Message.TYPE_TEXT);
        String clientId = Codec.get(fields, "clientId", "");

        Map<String, String> response = new LinkedHashMap<>();
        response.put("to", to);
        response.put("clientId", clientId);

        if (to.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "接收者不能为空");
            session.send(MessageType.CHAT_SEND_RESP, response);
            return;
        }
        if (content.isEmpty() && !Message.TYPE_TEXT.equals(msgType)) {
            response.put("ok", "0");
            response.put("message", "消息内容不能为空");
            session.send(MessageType.CHAT_SEND_RESP, response);
            return;
        }

        Message message = new Message(0, me, to, 0, content, msgType, false, false, TimeUtil.now());
        Message stored = messageDao.insert(message);
        long messageId = stored == null ? 0 : stored.id();
        String createdAt = stored == null ? message.createdAt() : stored.createdAt();

        boolean online = registry.isOnline(to);
        Map<String, String> push = new LinkedHashMap<>();
        push.put("id", String.valueOf(messageId));
        push.put("from", me);
        push.put("to", to);
        push.put("content", content);
        push.put("type", msgType);
        push.put("time", createdAt);
        push.put("offline", Codec.bool(!online));
        boolean delivered = registry.sendTo(to, Frame.of(MessageType.CHAT_RECV_PUSH, push));

        if (delivered) {
            messageDao.markDelivered(messageId);
        } else if (stored == null) {
            // 落库失败 + 对方不在线：只能先进内存队列，等对方上线再补发
            offlineQueue.enqueue(to, Frame.of(MessageType.OFFLINE_PUSH, push));
        }

        response.put("ok", "1");
        response.put("id", String.valueOf(messageId));
        response.put("time", createdAt);
        response.put("delivered", Codec.bool(delivered));
        response.put("message", delivered ? "已送达" : "对方不在线，已保存为离线消息");
        session.send(MessageType.CHAT_SEND_RESP, response);
    }

    /** 对方打开会话时回执已读，服务端把「我发给他的消息」标记已读并通知我 */
    private void handleReadAck(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        String peer = Codec.get(fields, "peer", "").trim();
        int affected = messageDao.markConversationRead(me, peer);
        Map<String, String> ack = Frame.newFields();
        ack.put("peer", me);
        ack.put("count", String.valueOf(affected));
        if (registry.isOnline(peer)) {
            registry.sendTo(peer, Frame.of(MessageType.READ_ACK_PUSH, ack));
        }
    }

    // ================================================================== 群聊

    private void handleGroupCreate(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        String name = Codec.get(fields, "name", "").trim();
        String announcement = Codec.get(fields, "announcement", "");
        String memberList = Codec.get(fields, "members", "");

        Map<String, String> response = new LinkedHashMap<>();
        if (name.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "群名称不能为空");
            session.send(MessageType.GROUP_CREATE_RESP, response);
            return;
        }
        Optional<ChatGroup> created = groupDao.createGroup(name, me, announcement);
        if (created.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "建群失败");
            session.send(MessageType.GROUP_CREATE_RESP, response);
            return;
        }
        ChatGroup group = created.get();
        List<String> invited = new ArrayList<>();
        for (String member : memberList.split(",")) {
            String username = member.trim();
            if (username.isEmpty() || username.equals(me)) {
                continue;
            }
            if (groupDao.addMember(group.id(), username)) {
                invited.add(username);
            }
        }
        response.put("ok", "1");
        response.put("message", "群创建成功，已邀请 " + invited.size() + " 位成员");
        response.putAll(group.toFields());
        session.send(MessageType.GROUP_CREATE_RESP, response);

        // 让所有成员（含自己）刷新群列表
        List<String> everyone = groupDao.memberUsernames(group.id());
        for (String username : everyone) {
            registry.sendTo(username, Frame.of(MessageType.GROUP_LIST_CHANGED_PUSH,
                    Map.of("reason", "group-created", "groupId", String.valueOf(group.id()))));
        }
        System.out.println("[服务端] " + me + " 创建群 " + group.name() + "（id=" + group.id() + "）");
    }

    private void handleGroupList(ClientSession session) {
        if (!requireLogin(session)) {
            return;
        }
        List<ChatGroup> groups = groupDao.listByUser(session.username());
        List<Map<String, String>> items = new ArrayList<>();
        for (ChatGroup group : groups) {
            items.add(group.toFields());
        }
        Map<String, String> header = Frame.newFields();
        header.put("owner", session.username());
        sendList(session, MessageType.GROUP_LIST_RESP, items, header);
    }

    private void handleGroupMembers(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        long groupId = Codec.getLong(fields, "groupId", 0);
        List<Map<String, String>> items = new ArrayList<>();
        Map<String, String> header = Frame.newFields();
        header.put("groupId", String.valueOf(groupId));
        Optional<ChatGroup> group = groupDao.findById(groupId);
        if (group.isPresent()) {
            header.put("groupName", group.get().name());
            header.put("announcement", group.get().announcement());
            header.put("ownerName", group.get().ownerName());
            for (GroupMember member : groupDao.listMembers(groupId)) {
                Map<String, String> item = member.toFields();
                item.put("online", Codec.bool(registry.isOnline(member.username())));
                items.add(item);
            }
        }
        sendList(session, MessageType.GROUP_MEMBER_RESP, items, header);
    }

    private void handleGroupInvite(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        long groupId = Codec.getLong(fields, "groupId", 0);
        String target = Codec.get(fields, "user", "").trim();
        Map<String, String> response = Frame.newFields();
        response.put("groupId", String.valueOf(groupId));
        response.put("user", target);

        if (!groupDao.isMember(groupId, me)) {
            response.put("ok", "0");
            response.put("message", "你不在该群中，无法邀请");
            session.send(MessageType.GROUP_INVITE_RESP, response);
            return;
        }
        if (userDao.findByUsername(target).isEmpty()) {
            response.put("ok", "0");
            response.put("message", "用户 " + target + " 不存在");
            session.send(MessageType.GROUP_INVITE_RESP, response);
            return;
        }
        boolean added = groupDao.addMember(groupId, target);
        response.put("ok", added ? "1" : "0");
        response.put("message", added ? "已把 " + target + " 拉入群聊" : target + " 已在群里");
        session.send(MessageType.GROUP_INVITE_RESP, response);

        if (added) {
            registry.sendTo(target, Frame.of(MessageType.GROUP_LIST_CHANGED_PUSH,
                    Map.of("reason", "invited", "groupId", String.valueOf(groupId))));
            broadcastGroupListChanged(groupId);
        }
    }

    private void handleGroupRemove(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        long groupId = Codec.getLong(fields, "groupId", 0);
        String target = Codec.get(fields, "user", "").trim();
        Map<String, String> response = Frame.newFields();
        response.put("groupId", String.valueOf(groupId));
        response.put("user", target);

        // 只有群主能踢人：这是最基本的权限边界，必须在服务端校验而不是靠界面隐藏按钮
        if (!groupDao.isOwner(groupId, me)) {
            response.put("ok", "0");
            response.put("message", "只有群主可以移除成员");
            session.send(MessageType.GROUP_REMOVE_RESP, response);
            return;
        }
        if (target.equals(me)) {
            response.put("ok", "0");
            response.put("message", "群主不能移除自己");
            session.send(MessageType.GROUP_REMOVE_RESP, response);
            return;
        }
        boolean removed = groupDao.removeMember(groupId, target);
        response.put("ok", removed ? "1" : "0");
        response.put("message", removed ? "已移除 " + target : "该用户不在群里");
        session.send(MessageType.GROUP_REMOVE_RESP, response);

        if (removed) {
            registry.sendTo(target, Frame.of(MessageType.GROUP_LIST_CHANGED_PUSH,
                    Map.of("reason", "removed", "groupId", String.valueOf(groupId))));
            broadcastGroupListChanged(groupId);
        }
    }

    private void handleGroupAnnounce(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        long groupId = Codec.getLong(fields, "groupId", 0);
        String announcement = Codec.get(fields, "announcement", "");
        Map<String, String> response = Frame.newFields();
        response.put("groupId", String.valueOf(groupId));

        if (!groupDao.isOwner(groupId, me)) {
            response.put("ok", "0");
            response.put("message", "只有群主可以发布公告");
            session.send(MessageType.GROUP_ANNOUNCE_PUSH, response);
            return;
        }
        boolean updated = groupDao.updateAnnouncement(groupId, announcement);
        response.put("ok", updated ? "1" : "0");
        response.put("announcement", announcement);
        response.put("from", me);
        response.put("time", TimeUtil.now());
        response.put("message", updated ? "公告已更新" : "更新失败");

        for (String username : groupDao.memberUsernames(groupId)) {
            registry.sendTo(username, Frame.of(MessageType.GROUP_ANNOUNCE_PUSH, response));
        }
    }

    private void handleGroupMessage(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        long groupId = Codec.getLong(fields, "groupId", 0);
        String content = Codec.get(fields, "content", "");
        String msgType = Codec.get(fields, "type", Message.TYPE_TEXT);

        Map<String, String> response = Frame.newFields();
        response.put("groupId", String.valueOf(groupId));
        if (groupId <= 0 || content.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "群号与内容不能为空");
            session.send(MessageType.GROUP_MSG_RESP, response);
            return;
        }
        if (!groupDao.isMember(groupId, me)) {
            response.put("ok", "0");
            response.put("message", "你不在该群中");
            session.send(MessageType.GROUP_MSG_RESP, response);
            return;
        }

        Message message = new Message(0, me, "", groupId, content, msgType, true, false, TimeUtil.now());
        Message stored = messageDao.insert(message);
        String createdAt = stored == null ? message.createdAt() : stored.createdAt();
        long messageId = stored == null ? 0 : stored.id();

        Map<String, String> push = new LinkedHashMap<>();
        push.put("id", String.valueOf(messageId));
        push.put("groupId", String.valueOf(groupId));
        push.put("from", me);
        push.put("content", content);
        push.put("type", msgType);
        push.put("time", createdAt);
        push.put("role", groupDao.isOwner(groupId, me) ? GroupMember.OWNER : GroupMember.MEMBER);
        // 群消息广播给除发送者外的全部成员（发送者本地已回显）
        int receivers = 0;
        for (String username : groupDao.memberUsernames(groupId)) {
            if (username.equals(me)) {
                continue;
            }
            if (registry.sendTo(username, Frame.of(MessageType.GROUP_MSG_PUSH, push))) {
                receivers++;
            }
        }
        response.put("ok", "1");
        response.put("id", String.valueOf(messageId));
        response.put("time", createdAt);
        response.put("message", "已发送给 " + receivers + " 位在线成员");
        session.send(MessageType.GROUP_MSG_RESP, response);
    }

    // ================================================================== 文件

    private void handleFileSend(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        String to = Codec.get(fields, "to", "").trim();
        String fileName = Codec.get(fields, "fileName", "");
        long fileSize = Codec.getLong(fields, "fileSize", 0);
        String data = Codec.get(fields, "data", "");

        Map<String, String> response = new LinkedHashMap<>();
        response.put("to", to);
        response.put("fileName", fileName);

        if (to.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "接收者不能为空");
            session.send(MessageType.FILE_SEND_RESP, response);
            return;
        }
        String savedPath = fileHandler.save(me, to, fileName, data, fileSize);
        if (savedPath.isEmpty()) {
            response.put("ok", "0");
            response.put("message", "文件保存失败（可能超过 " + FileTransferHandler.readableSize(FileTransferHandler.MAX_FILE_BYTES) + " 上限）");
            session.send(MessageType.FILE_SEND_RESP, response);
            return;
        }
        // 文件消息也写一条聊天记录，这样历史查询里能看到「某时发过一个文件」
        messageDao.insert(new Message(0, me, to, 0, "[文件] " + fileName, Message.TYPE_FILE, true, false, ""));

        Map<String, String> push = new LinkedHashMap<>();
        push.put("from", me);
        push.put("fileName", fileName);
        push.put("fileSize", String.valueOf(fileSize));
        push.put("serverPath", savedPath);
        push.put("data", data);
        push.put("time", TimeUtil.now());
        boolean delivered = registry.sendTo(to, Frame.of(MessageType.FILE_SEND_PUSH, push));

        response.put("ok", "1");
        response.put("serverPath", savedPath);
        response.put("delivered", Codec.bool(delivered));
        response.put("message", delivered ? "文件已发送" : "对方不在线，文件已保存在服务器");
        session.send(MessageType.FILE_SEND_RESP, response);
    }

    // ================================================================== 记录查询

    /**
     * 历史记录查询：支持「会话 + 时间范围 + 关键字 + 分页」四种条件的任意组合。
     * <p>
     * 分页信息（page/pageSize/total/pages）放在首帧的附加字段里回给客户端，
     * 界面据此就能显示「第 2/5 页」并决定上一页/下一页按钮是否可用，
     * 不需要再发一次「查总数」的请求。
     */
    private void handleHistory(ClientSession session, Map<String, String> fields) {
        if (!requireLogin(session)) {
            return;
        }
        String me = session.username();
        long groupId = Codec.getLong(fields, "groupId", 0);
        String peer = Codec.get(fields, "peer", "").trim();
        String keyword = Codec.get(fields, "keyword", "");
        String from = Codec.get(fields, "from", "");
        String to = Codec.get(fields, "to", "");
        int page = Math.max(Codec.getInt(fields, "page", 1), 1);
        int pageSize = Pager.normalizePageSize(Codec.getInt(fields, "pageSize", Pager.DEFAULT_PAGE_SIZE));
        boolean filtered = !keyword.isBlank() || !from.isBlank() || !to.isBlank();

        List<Message> messages;
        long total;
        if (groupId > 0) {
            if (!groupDao.isMember(groupId, me)) {
                error(session, "你不在该群中，无法查询群记录");
                return;
            }
            if (filtered) {
                total = messageDao.countGroupSearch(groupId, keyword, from, to);
                messages = messageDao.searchGroup(groupId, keyword, from, to, page, pageSize);
            } else {
                total = messageDao.countGroupConversation(groupId);
                messages = messageDao.loadGroupConversation(groupId, page, pageSize);
            }
        } else {
            if (peer.isEmpty()) {
                error(session, "查询私聊记录时必须指定对方用户名");
                return;
            }
            if (filtered) {
                total = messageDao.countSearch(me, peer, keyword, from, to);
                messages = messageDao.search(me, peer, keyword, from, to, Integer.MAX_VALUE);
                messages = Pager.slice(messages, page, pageSize);
            } else {
                total = messageDao.countConversation(me, peer);
                messages = messageDao.loadConversation(me, peer, page, pageSize);
            }
        }

        List<Map<String, String>> items = new ArrayList<>();
        for (Message message : messages) {
            items.add(message.toFields());
        }
        Map<String, String> header = Frame.newFields();
        header.put("page", String.valueOf(page));
        header.put("pageSize", String.valueOf(pageSize));
        header.put("total", String.valueOf(total));
        header.put("pages", String.valueOf(Pager.totalPages(total, pageSize)));
        header.put("groupId", String.valueOf(groupId));
        header.put("peer", peer);
        header.put("keyword", keyword);
        // 把客户端的 prepend 意图原样带回：客户端据此决定「合并到头部」还是「整体替换」
        header.put("prepend", Codec.get(fields, "prepend", "0"));
        // source 用来区分「会话内加载更早」与「历史查询窗口」两个请求方，回包时原样带回
        header.put("source", Codec.get(fields, "source", "chat"));
        sendList(session, MessageType.HISTORY_RESP, items, header);
    }

    // ================================================================== 推送与工具

    /** 上线时把待处理的好友申请推给客户端 */
    private void pushPendingFriendRequests(String username) {
        for (FriendRequest request : friendDao.pendingRequests(username)) {
            Map<String, String> push = request.toFields();
            push.put("to", username);
            registry.sendTo(username, Frame.of(MessageType.FRIEND_REQUEST_PUSH, push));
        }
    }

    /**
     * 上线时补发离线消息。
     * <p>
     * 顺序是「先内存队列、后数据库未投递」：内存队列里放的是落库失败的消息，
     * 时间上更早，先补发更符合聊天的时间顺序。补发完成后统一标记已投递，
     * 保证同一条消息不会在下次登录时重复出现。
     */
    private void pushOfflineMessages(ClientSession session, String username) {
        int pushed = 0;
        for (Frame queued : offlineQueue.drain(username)) {
            session.send(queued);
            pushed++;
        }
        List<Message> undelivered = messageDao.loadUndelivered(username);
        for (Message message : undelivered) {
            Map<String, String> push = message.toFields();
            push.put("offline", "1");
            session.send(MessageType.OFFLINE_PUSH, push);
            pushed++;
        }
        if (!undelivered.isEmpty()) {
            messageDao.markAllDelivered(username);
            // 补发即标记已读：消息已经渲染进聊天窗口，再留着「未读」会与界面表现矛盾
            messageDao.markAllRead(username);
        }
        if (pushed > 0) {
            System.out.println("[服务端] 向 " + username + " 补发离线消息 " + pushed + " 条");
        }
    }

    /** 把某人的在线状态推送给他的所有好友 */
    private void pushStatusToFriends(String username, String status) {
        Map<String, String> fields = Frame.newFields();
        fields.put("username", username);
        fields.put("status", status);
        fields.put("label", UserStatus.labelOf(status));
        for (Friend friend : friendDao.listByUser(username)) {
            registry.sendTo(friend.friendUsername(), Frame.of(MessageType.STATUS_PUSH, fields));
        }
    }

    /** 通知某人的所有好友刷新好友列表（资料变更、被删好友等场景） */
    private void pushFriendListChangedToFriends(String username) {
        Map<String, String> fields = Frame.newFields();
        fields.put("reason", "profile-updated");
        fields.put("username", username);
        for (Friend friend : friendDao.listByUser(username)) {
            registry.sendTo(friend.friendUsername(), Frame.of(MessageType.FRIEND_LIST_CHANGED_PUSH, fields));
        }
    }

    /** 通知群内所有成员刷新群列表 */
    private void broadcastGroupListChanged(long groupId) {
        Map<String, String> fields = Frame.newFields();
        fields.put("reason", "member-changed");
        fields.put("groupId", String.valueOf(groupId));
        for (String username : groupDao.memberUsernames(groupId)) {
            registry.sendTo(username, Frame.of(MessageType.GROUP_LIST_CHANGED_PUSH, fields));
        }
    }

    /** 未登录时拒绝业务请求（心跳与登录注册除外） */
    private boolean requireLogin(ClientSession session) {
        if (session.isLoggedIn()) {
            return true;
        }
        error(session, "请先登录");
        return false;
    }

    private static void error(ClientSession session, String message) {
        session.send(MessageType.ERROR_RESP, Map.of("error", message == null ? "" : message));
    }

    /**
     * 分帧发送一个列表。
     * <p>
     * 空列表也必须发「首帧 + 末帧」：客户端收到末帧才会刷新界面。
     * 如果空列表时什么都不发，界面就会一直停在「加载中」，这是列表类协议最常见的坑。
     */
    private void sendList(ClientSession session, MessageType type,
                          List<Map<String, String>> items, Map<String, String> header) {
        Map<String, String> begin = new LinkedHashMap<>();
        if (header != null) {
            begin.putAll(header);
        }
        begin.put("begin", "1");
        begin.put("total", String.valueOf(items.size()));
        session.send(type, begin);

        for (Map<String, String> item : items) {
            session.send(type, item);
        }

        Map<String, String> end = Frame.newFields();
        if (header != null) {
            end.putAll(header);
        }
        end.put("end", "1");
        end.put("total", String.valueOf(items.size()));
        session.send(type, end);
    }
}
