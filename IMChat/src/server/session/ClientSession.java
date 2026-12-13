package server.session;

import common.Frame;
import common.UserStatus;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一条客户端长连接的服务端侧会话对象。
 * <p>
 * <b>为什么写数据要单独一个线程？</b>
 * 这是本系统里最关键的并发取舍。如果业务线程直接往 Socket 写：
 * <ul>
 *   <li>多个业务线程（A 给 B 发消息、C 给 B 发消息）会并发调用同一个 OutputStream，
 *       必须为此加锁，一旦某个客户端网络卡住，<b>持锁的写会阻塞其它所有人</b>；</li>
 *   <li>TCP 发送缓冲区满时 {@code write} 会阻塞，业务线程被拖住，
 *       连锁导致消息分发全线变慢。</li>
 * </ul>
 * 因此这里采用「<b>出站队列 + 单写线程</b>」：业务线程只做 {@code offer} 入队（几乎无等待、
 * 不会因为某个慢客户端而阻塞），由专属写线程顺序取出并写出。
 * 队列有界（{@link #OUTBOX_CAPACITY}），满了就丢弃最旧的一帧并计数——宁可让一个已经
 * 卡死的客户端丢消息，也不能让它把整个服务端的内存拖垮。
 * <p>
 * 会话状态（用户名、状态、最近活跃时间）会被读写线程并发访问：
 * {@code username/status/lastActive/closed} 都声明为 {@code volatile}，
 * 保证一个线程的修改对另一个线程立即可见，而不需要为读一个字符串去加锁。
 */
public final class ClientSession {

    /** 出站队列容量：突发的群消息广播靠它吸收，超出的丢弃最旧帧 */
    private static final int OUTBOX_CAPACITY = 2000;

    /** 优雅关闭的最长等待时间：写完待发帧的正常耗时远小于它，超时说明对端已经不可写 */
    private static final long CLOSE_GRACE_MILLIS = 1500L;

    /** 未登录状态下的占位用户名 */
    public static final String ANONYMOUS = "";

    private final Socket socket;
    private final OutputStream rawOut;
    private final LinkedBlockingQueue<Frame> outbox = new LinkedBlockingQueue<>(OUTBOX_CAPACITY);
    private final Thread senderThread;
    private final String remoteAddress;
    private final Runnable onClose;

    private final AtomicLong sentFrames = new AtomicLong();
    private final AtomicLong droppedFrames = new AtomicLong();
    /** 清理（关 socket + 回调）只会执行一次的开关 */
    private final java.util.concurrent.atomic.AtomicBoolean cleanupDone =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** 哨兵帧：入队即表示「可以退出写线程」，比 interrupt 更温和，不会打断正在进行的写 */
    private static final Frame POISON = Frame.of(-1);

    private volatile String username = ANONYMOUS;
    private volatile String status = UserStatus.ONLINE;
    private volatile long lastActive = System.currentTimeMillis();
    private volatile boolean closed;

    public ClientSession(Socket socket, Runnable onClose) throws IOException {
        this.socket = socket;
        this.rawOut = new BufferedOutputStream(socket.getOutputStream());
        this.onClose = onClose;
        this.remoteAddress = socket.getInetAddress().getHostAddress() + ":" + socket.getPort();
        this.senderThread = new Thread(this::sendLoop, "im-sender-" + remoteAddress);
        this.senderThread.setDaemon(true);
        this.senderThread.start();
    }

    /** 写线程主循环：顺序写出，直到收到哨兵或写出失败 */
    private void sendLoop() {
        try {
            while (true) {
                Frame frame = outbox.take();
                if (frame == POISON) {
                    break;
                }
                try {
                    rawOut.write(frame.toBytes());
                    rawOut.flush();
                    sentFrames.incrementAndGet();
                } catch (IOException e) {
                    // 对端已断开：终止写线程并触发统一清理
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            // 队列已排空（或写出失败）才真正关闭 socket
            closeSocket();
        }
    }

    /**
     * 投递一帧到客户端。非阻塞：队列满时丢最旧的一帧。
     *
     * @return true 表示成功入队（不保证已写出）
     */
    public boolean send(Frame frame) {
        if (closed || frame == null) {
            return false;
        }
        boolean accepted = outbox.offer(frame);
        if (!accepted) {
            outbox.poll();
            droppedFrames.incrementAndGet();
            accepted = outbox.offer(frame);
        }
        return accepted;
    }

    public boolean send(int type, Map<String, String> fields) {
        return send(Frame.of(type, fields));
    }

    public boolean send(common.MessageType type, Map<String, String> fields) {
        return send(type.code(), fields);
    }

    /**
     * 关闭会话：<b>先让队列里的帧写完，再关 socket</b>，幂等。
     * <p>
     * <b>为什么不能直接 {@code socket.close()}？</b>
     * 这是实现「重复登录踢下线」时踩过的坑：踢人流程是
     * 「给旧连接发 KICK_OUT_PUSH → 关闭旧连接」，而发送是异步入队、
     * 由写线程负责真正写出的。如果立刻关掉 socket，
     * <b>那条踢下线通知很可能还没被写出去就被丢弃</b>，
     * 用户表现为「莫名其妙掉线、什么提示都没有」。
     * <p>
     * 因此这里改成优雅关闭：先入队哨兵 {@link #POISON} 让写线程把前面排队的帧全部写完，
     * 再等它自行关闭 socket；只有一个短超时（{@link #CLOSE_GRACE_MILLIS}）作为兜底——
     * 万一对端不读数据导致写阻塞，也要保证连接最终一定会被回收。
     */
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        outbox.offer(POISON);
        if (Thread.currentThread() == senderThread) {
            closeSocket();
            return;
        }
        try {
            senderThread.join(CLOSE_GRACE_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        closeSocket();
    }

    /** 真正的关闭动作；用 CAS 保证 socket 关闭与 onClose 回调各自最多执行一次 */
    private void closeSocket() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // 关闭时的异常没有处理价值
        }
        if (cleanupDone.compareAndSet(false, true) && onClose != null) {
            onClose.run();
        }
    }

    /** 登录成功后绑定用户名 */
    public void bindUser(String username) {
        this.username = username == null ? ANONYMOUS : username;
        touch();
    }

    public void unbindUser() {
        this.username = ANONYMOUS;
    }

    public boolean isLoggedIn() {
        return username != null && !username.isEmpty();
    }

    public String username() {
        return username;
    }

    public String status() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status == null ? UserStatus.ONLINE : status;
        touch();
    }

    /** 刷新活跃时间：任何一次收到数据都算「活着」 */
    public void touch() {
        lastActive = System.currentTimeMillis();
    }

    public long idleMillis() {
        return System.currentTimeMillis() - lastActive;
    }

    public String remoteAddress() {
        return remoteAddress;
    }

    public boolean isClosed() {
        return closed;
    }

    public long sentFrames() {
        return sentFrames.get();
    }

    public long droppedFrames() {
        return droppedFrames.get();
    }

    @Override
    public String toString() {
        return (isLoggedIn() ? username : "(未登录)") + "@" + remoteAddress
                + "[" + status + ",待发=" + outbox.size() + "]";
    }
}
