package server.net;

import db.DatabaseManager;
import server.handler.RequestDispatcher;
import server.session.SessionRegistry;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 服务端主循环：监听端口、用线程池处理并发连接、定期收割心跳超时的连接。
 * <p>
 * <b>为什么用线程池而不是「一连接一 new Thread」？</b>
 * 课程演示时客户端数量很小，但「一连接一线程」的写法有真实缺陷：
 * 线程创建/销毁成本高、无法限制总数，恶意或异常客户端可以轻易把线程数堆到上千导致不可用。
 * 线程池把「并发度」变成一个有界资源（这里是 64），排队等待的连接的读操作
 * 只是暂时不被读取——TCP 接收缓冲区会兜住这段时间的数据，不会丢消息。
 * <p>
 * <b>为什么 accept 循环单独一个线程？</b>
 * {@code accept()} 是阻塞调用。如果它在主线程里跑，主线程就无法做别的（例如关闭服务端）；
 * 更严重的是，如果我们把它也丢进连接线程池，池被占满时就会导致「无法接受新连接」——
 * 这正是把 accept 与业务处理混用一个池的经典死锁隐患。
 * <p>
 * <b>心跳清理为什么用 ScheduledExecutorService？</b>
 * 定时任务最忌讳「自己 sleep 再递归调用」，那样既不好控制也无法优雅停止。
 * 调度器可以精确设定首次延迟与间隔，且 {@code stop()} 时能一次性取消。
 */
public final class ChatServer {

    /** 默认端口：与客户端约定好的固定端口，便于演示 */
    public static final int DEFAULT_PORT = 9527;

    /** 并发连接处理线程上限 */
    private static final int CONNECTION_POOL_SIZE = 64;

    /** 心跳超时阈值：客户端每 20 秒发一次心跳，90 秒没动静即判定掉线 */
    public static final long HEARTBEAT_TIMEOUT_MILLIS = 90_000L;

    /** 超时收割的检查间隔 */
    private static final long SWEEP_INTERVAL_SECONDS = 30L;

    private final int port;
    private final SessionRegistry registry = new SessionRegistry();
    private final RequestDispatcher dispatcher;
    private final ExecutorService connectionPool;
    private final ScheduledExecutorService scheduler;

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;

    public ChatServer() {
        this(DEFAULT_PORT);
    }

    public ChatServer(int port) {
        this.port = port;
        this.dispatcher = new RequestDispatcher(registry);
        this.connectionPool = Executors.newFixedThreadPool(CONNECTION_POOL_SIZE, namedFactory("im-conn"));
        this.scheduler = Executors.newSingleThreadScheduledExecutor(namedFactory("im-sweeper"));
    }

    /**
     * 绑定端口并后台启动服务。
     * <p>
     * <b>绑定是同步的</b>：方法返回时端口一定已经监听成功（或抛异常）。
     * 这样调用方可以立刻拿到 {@link #boundPort()}（端口填 0 时是系统分配的随机端口），
     * 客户端才知道该连哪里。若把绑定也放到后台线程里，就会出现「客户端先连、服务端还没监听」的时序竞争。
     */
    public void start() throws IOException {
        if (running) {
            return;
        }
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(port));
        running = true;

        DatabaseManager.getInstance().initialize();

        acceptThread = new Thread(this::acceptLoop, "im-accept-" + boundPort());
        acceptThread.setDaemon(true);
        acceptThread.start();

        scheduler.scheduleWithFixedDelay(this::sweepIdleSessions,
                SWEEP_INTERVAL_SECONDS, SWEEP_INTERVAL_SECONDS, TimeUnit.SECONDS);

        System.out.println("==========================================================");
        System.out.println(" 即时通讯系统 服务端已启动");
        System.out.println("   监听端口 : " + boundPort());
        System.out.println("   数据库   : " + (DatabaseManager.getInstance().isAvailable()
                ? "已连接（" + db.DbConfig.describe() + "）" : "不可用，已启用内存兜底模式"));
        System.out.println("   心跳超时 : " + (HEARTBEAT_TIMEOUT_MILLIS / 1000) + " 秒");
        System.out.println("==========================================================");
    }

    /** 后台启动，失败不抛异常（供 Main 在界面上提示用） */
    public boolean startQuietly() {
        try {
            start();
            return true;
        } catch (IOException e) {
            System.out.println("[服务端] 启动失败：" + e.getMessage());
            return false;
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                socket.setTcpNoDelay(true);
                ClientHandler handler = new ClientHandler(socket, registry, dispatcher);
                connectionPool.execute(handler);
                System.out.println("[服务端] 新连接 " + handler.session().remoteAddress()
                        + "，当前连接数 " + registry.connectionCount());
            } catch (IOException e) {
                if (running) {
                    System.out.println("[服务端] accept 异常：" + e.getMessage());
                }
                // running=false 时是 stop() 关闭了 ServerSocket，属于正常退出路径
            }
        }
    }

    /** 收割心跳超时连接：只有服务端主动清理，才能真正防住「半开连接」 */
    private void sweepIdleSessions() {
        try {
            int swept = registry.sweepIdle(HEARTBEAT_TIMEOUT_MILLIS);
            if (swept > 0) {
                System.out.println("[服务端] 心跳超时清理 " + swept + " 条连接，" + registry.describe());
            }
        } catch (RuntimeException e) {
            System.out.println("[服务端] 心跳清理异常：" + e);
        }
    }

    /** 优雅停机：先停 accept，再断开所有连接，最后关线程池 */
    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
            // 关闭异常无需处理
        }
        registry.closeAll();
        scheduler.shutdownNow();
        connectionPool.shutdownNow();
        System.out.println("[服务端] 已停止");
    }

    /** 实际监听的端口（构造时传 0 则为系统分配的随机端口） */
    public int boundPort() {
        return serverSocket == null ? port : serverSocket.getLocalPort();
    }

    public boolean isRunning() {
        return running;
    }

    public SessionRegistry registry() {
        return registry;
    }

    public RequestDispatcher dispatcher() {
        return dispatcher;
    }

    /** 带序号命名的线程工厂：jstack 里一眼能看出是哪类线程、第几条 */
    private static ThreadFactory namedFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
