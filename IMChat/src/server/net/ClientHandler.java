package server.net;

import common.Frame;
import common.FrameDecoder;
import common.MessageType;
import common.ProtocolException;
import common.UserStatus;
import server.db.FriendDao;
import server.db.UserDao;
import server.handler.RequestDispatcher;
import server.session.ClientSession;
import server.session.SessionRegistry;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.util.Arrays;
import java.util.Map;

/**
 * 每条客户端连接的处理线程（Runnable，交给线程池执行）。
 * <p>
 * 职责只有四件事：<b>读字节 → 拆帧 → 交给分发器 → 统一清理</b>。
 * 业务逻辑一行都不在这里，因此这个类几乎不会随着功能增加而改动。
 * <p>
 * <b>读循环为什么要用累积解码器？</b>
 * TCP 是字节流，一次 {@code read} 的返回值与「一条消息」毫无对应关系。
 * {@link FrameDecoder} 负责把任意切分的字节还原成完整帧，本类只负责「读多少灌多少」。
 * 三个容易踩的坑都在这几行里处理掉了：
 * <ul>
 *   <li>{@code read} 返回 {@code -1} 才是对端正常关闭，返回 0 在某些实现里也会出现，
 *       不能当成「读完了」；</li>
 *   <li>必须用 {@code copyOf(chunk, read)} 截出有效长度再喂给解码器，
 *       否则数组尾部的历史数据会被重复解析；</li>
 *   <li>协议异常（魔数错位）必须直接断开，继续读只会解析出垃圾。</li>
 * </ul>
 * <b>为什么不在这里做心跳定时发送？</b>
 * 心跳由客户端定期发、服务端被动应答即可：服务端只需要在
 * {@link SessionRegistry#sweepIdle} 里按「最近活跃时间」收割，
 * 一条连接一个定时器反而会带来大量无谓的线程。
 */
public final class ClientHandler implements Runnable {

    /** 单次读取的缓冲区大小：4KB 足以一次读满大多数聊天帧，又不会浪费内存 */
    private static final int READ_BUFFER = 4096;

    private final Socket socket;
    private final SessionRegistry registry;
    private final RequestDispatcher dispatcher;
    private final UserDao userDao = new UserDao();
    private final FriendDao friendDao = new FriendDao();
    private final ClientSession session;
    /** 清理只执行一次的开关：读循环结束与关闭回调可能同时触发 */
    private final java.util.concurrent.atomic.AtomicBoolean cleaned =
            new java.util.concurrent.atomic.AtomicBoolean();

    public ClientHandler(Socket socket, SessionRegistry registry, RequestDispatcher dispatcher) throws IOException {
        this.socket = socket;
        this.registry = registry;
        this.dispatcher = dispatcher;
        // onClose 回调指向 cleanup：无论从哪个线程发起关闭，清理逻辑都只执行一次
        this.session = new ClientSession(socket, this::cleanup);
        registry.add(session);
    }

    public ClientSession session() {
        return session;
    }

    @Override
    public void run() {
        String remote = session.remoteAddress();
        try (InputStream in = new BufferedInputStream(socket.getInputStream())) {
            FrameDecoder decoder = new FrameDecoder();
            byte[] chunk = new byte[READ_BUFFER];
            int read;
            while (!session.isClosed() && (read = in.read(chunk)) != -1) {
                session.touch();
                for (Frame frame : decoder.feed(Arrays.copyOf(chunk, read))) {
                    dispatcher.dispatch(session, frame);
                }
            }
        } catch (ProtocolException e) {
            System.out.println("[服务端] " + remote + " 协议错误，断开连接：" + e.getMessage());
        } catch (IOException e) {
            // 客户端直接关闭窗口就会走到这里，属于正常现象，只记录一行简短日志
            System.out.println("[服务端] " + remote + " 连接结束：" + e.getMessage());
        } catch (RuntimeException e) {
            System.out.println("[服务端] " + remote + " 处理异常：" + e);
        } finally {
            cleanup();
        }
    }

    /**
     * 统一的连接清理。
     * <p>
     * <b>为什么需要 CAS 保证只执行一次？</b>
     * 清理有两条触发路径：读循环的 {@code finally}（对端断开）与
     * {@link ClientSession} 的关闭回调（服务端主动踢人）。两者都可能先发生，
     * 于是清理会被调用两次——表现为日志打印两遍、状态推送重复发送。
     * 用一个 {@code AtomicBoolean} 收口，两条路径合流成一次真正的清理。
     * <p>
     * 关键点是把「在线状态落库」也做掉：否则用户直接关窗口（不走登出请求）后，
     * 数据库里会永远留着 {@code ONLINE}，别人看到的状态就是错的。
     */
    private void cleanup() {
        if (!cleaned.compareAndSet(false, true)) {
            return;
        }
        String username = session.username();
        if (username != null && !username.isEmpty()) {
            registry.detach(session);
            userDao.updateStatus(username, UserStatus.OFFLINE);
            Map<String, String> fields = Frame.newFields();
            fields.put("username", username);
            fields.put("status", UserStatus.OFFLINE);
            fields.put("label", UserStatus.labelOf(UserStatus.OFFLINE));
            for (var friend : friendDao.listByUser(username)) {
                registry.sendTo(friend.friendUsername(), Frame.of(MessageType.STATUS_PUSH, fields));
            }
            System.out.println("[服务端] " + username + " 离线，" + registry.describe());
        } else {
            System.out.println("[服务端] " + session.remoteAddress() + " 未登录连接已关闭");
        }
        registry.remove(session);
    }
}
