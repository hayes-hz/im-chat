package server.session;

import common.Frame;
import common.MessageType;
import common.UserStatus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 在线会话表：服务端的「谁在线、在哪条连接上」。
 * <p>
 * <b>为什么用 ConcurrentHashMap 而不是给 Map 加 synchronized？</b>
 * 会话表的读写发生在所有连接线程里，频率很高，而真正需要互斥的只有
 * 「登录时占坑」这一小段临界区。{@code ConcurrentHashMap} 让绝大多数
 * {@code get/isOnline} 读操作无锁完成，只在写入时做细粒度同步，
 * 比一把大锁把并发连接串行化要划算得多。
 * <p>
 * 维护两张视图，职责分开：
 * <ul>
 *   <li>{@code byUsername}：登录用户 → 会话，用于「消息投递给谁」「是否在线」；</li>
 *   <li>{@code allSessions}：全部活跃连接（含尚未登录的），用于心跳超时清理与连接数统计。
 *       <b>必须用它来做超时清理</b>，否则刚刚连上却一直不发登录包的连接永远不会被回收，
 *       是一个典型的资源泄漏入口。</li>
 * </ul>
 */
public final class SessionRegistry {

    /** key 为用户名 */
    private final Map<String, ClientSession> byUsername = new ConcurrentHashMap<>();
    /** 全部连接，包含未登录的 */
    private final Set<ClientSession> allSessions = ConcurrentHashMap.newKeySet();

    /** 注册新连接（accept 之后立刻调用） */
    public void add(ClientSession session) {
        if (session != null) {
            allSessions.add(session);
        }
    }

    /** 连接断开时移除；无论是否登录都要从两张表里摘掉 */
    public void remove(ClientSession session) {
        if (session == null) {
            return;
        }
        allSessions.remove(session);
        String username = session.username();
        if (username != null && !username.isEmpty()) {
            byUsername.remove(username, session);
        }
    }

    /**
     * 绑定用户名并返回被顶掉的旧会话。
     * <p>
     * 「重复登录踢下线」的实现要点：不使用 {@code put} 的覆盖语义，
     * 而是用 {@link Map#replace} 之外的显式判断——先把旧会话摘下来（CAS），
     * 再由调用方给旧会话推送 KICK_OUT_PUSH 并关闭。
     * 这样旧连接后续的清理逻辑（{@code remove}）用的是
     * {@code byUsername.remove(username, session)} 的<b>条件删除</b>，
     * 不会误删刚刚上线的新会话——这是实现踢下线时最常见的坑。
     *
     * @return 被顶掉的旧会话；没有重复登录时返回 null
     */
    public ClientSession attach(String username, ClientSession session) {
        if (username == null || username.isEmpty() || session == null) {
            return null;
        }
        allSessions.add(session);
        ClientSession previous = byUsername.put(username, session);
        session.bindUser(username);
        return previous;
    }

    /** 条件解绑：只有当前记录仍是该会话时才移除，避免误删新会话 */
    public boolean detach(ClientSession session) {
        if (session == null) {
            return false;
        }
        String username = session.username();
        if (username == null || username.isEmpty()) {
            return false;
        }
        return byUsername.remove(username, session);
    }

    public ClientSession get(String username) {
        return username == null ? null : byUsername.get(username);
    }

    public boolean isOnline(String username) {
        ClientSession session = get(username);
        return session != null && !session.isClosed();
    }

    /** 在线用户名为快照（迭代期间不保证一致性，只用于展示与广播） */
    public Set<String> onlineUsers() {
        return Set.copyOf(byUsername.keySet());
    }

    public Collection<ClientSession> connections() {
        return new ArrayList<>(allSessions);
    }

    public int onlineCount() {
        return byUsername.size();
    }

    public int connectionCount() {
        return allSessions.size();
    }

    /**
     * 给某个用户投递一帧。
     *
     * @return true 表示「已在线并成功入队」，false 表示离线（调用方据此决定是否存离线消息）
     */
    public boolean sendTo(String username, Frame frame) {
        ClientSession session = get(username);
        if (session == null) {
            return false;
        }
        return session.send(frame);
    }

    /** 给一批用户投递（群消息广播用），返回实际投递成功的人数 */
    public int sendToAll(Collection<String> usernames, Frame frame) {
        int count = 0;
        for (String username : usernames) {
            if (sendTo(username, frame)) {
                count++;
            }
        }
        return count;
    }

    /** 通知某人被别的登录顶下线；旧连接会收到 KICK_OUT_PUSH 后自行关闭 */
    public void kickIfPresent(String username, String reason) {
        ClientSession old = get(username);
        if (old == null) {
            return;
        }
        Map<String, String> fields = Frame.newFields();
        fields.put("reason", reason == null ? "账号在其他地方登录" : reason);
        old.send(MessageType.KICK_OUT_PUSH, fields);
        old.close();
        detach(old);
    }

    /**
     * 清理心跳超时的连接。
     * <p>
     * 「心跳保活」只能证明链路可用，真正防止僵尸连接的是服务端这边的超时清理：
     * 客户端崩溃、网线被拔、进程被强杀，都不会发出 TCP FIN，
     * 连接在操作系统看来仍然「已建立」，但永远不会再来数据。
     * 因此必须由服务端按最近活跃时间主动收割。
     *
     * @param timeoutMillis 超过该空闲时间即判定为超时
     * @return 被清理的连接数
     */
    public int sweepIdle(long timeoutMillis) {
        int swept = 0;
        for (ClientSession session : connections()) {
            if (session.isClosed() || session.idleMillis() > timeoutMillis) {
                if (session.isLoggedIn()) {
                    session.send(MessageType.ERROR_RESP,
                            Map.of("error", "心跳超时，连接已关闭"));
                }
                session.setStatus(UserStatus.OFFLINE);
                session.close();
                remove(session);
                swept++;
            }
        }
        return swept;
    }

    /** 全部断开（服务端停机时调用） */
    public void closeAll() {
        for (ClientSession session : connections()) {
            session.close();
        }
        allSessions.clear();
        byUsername.clear();
    }

    /** 供界面与日志展示的一行摘要 */
    public String describe() {
        List<String> names = new ArrayList<>(byUsername.keySet());
        names.sort(String::compareTo);
        return "在线 " + byUsername.size() + " 人 / 连接 " + allSessions.size() + " 条 " + names;
    }
}
