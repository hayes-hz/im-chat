package client.net;

import common.Frame;
import common.FrameDecoder;
import common.MessageType;
import common.ProtocolException;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 客户端网络连接：一条到服务端的长连接 + 一个收帧线程 + 一个心跳定时器。
 * <p>
 * <b>为什么发送要加锁？</b>
 * 界面线程（点发送按钮）和心跳线程（定时器）都会往同一个 Socket 写数据。
 * 一次 {@code write} 必须是原子的——如果两条消息的字节交错写入，
 * 接收方就会解析出「半条 A + 半条 B」，协议直接崩。
 * 因此写操作统一在 {@code writeLock} 上同步。写的是小帧且已缓冲，
 * 持锁时间极短，不会影响界面响应。
 * <p>
 * <b>心跳为什么必须由客户端发起？</b>
 * 客户端的地址通常是 NAT / 防火墙后面的私网地址，服务端无法主动连回客户端；
 * 而且「心跳」的真正作用不是让对方知道我还活着（reply 也一样），
 * 而是<b>定期在链路上产生流量，避免中间设备的空闲连接被回收</b>。
 * 所以由持有长连接的一方定时发包最合理。
 * <p>
 * <b>监听器用 CopyOnWriteArrayList</b>：读操作（收帧回调）远多于写操作（注册/注销），
 * 且回调期间可能有界面被关闭并注销监听器——写时复制保证遍历时不会抛
 * {@code ConcurrentModificationException}。
 */
public final class ChatClient {

    public static final String DEFAULT_HOST = "127.0.0.1";

    /** 心跳间隔：服务端超时阈值为 90 秒，20 秒一次留足了容错余量（丢两次心跳仍不会误杀） */
    private static final long HEARTBEAT_SECONDS = 20L;

    private final List<ClientListener> listeners = new CopyOnWriteArrayList<>();
    private final Object writeLock = new Object();
    private final ScheduledExecutorService heartbeatScheduler =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "im-client-heartbeat");
                thread.setDaemon(true);
                return thread;
            });

    private Socket socket;
    private OutputStream out;
    private Thread readerThread;
    private volatile boolean running;
    private String host = DEFAULT_HOST;
    private int port;
    private Runnable heartbeatTask;

    public void addListener(ClientListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(ClientListener listener) {
        listeners.remove(listener);
    }

    public boolean isConnected() {
        return running && socket != null && socket.isConnected() && !socket.isClosed();
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public String endpoint() {
        return host + ":" + port;
    }

    /**
     * 建立连接并启动收帧线程与心跳。
     * <p>
     * 用 {@link Socket#connect} 带超时，而不是直接 new Socket(host, port)：
     * 后者在目标不可达时会阻塞到操作系统默认超时（Windows 上可能长达 20 秒），
     * 界面会「假死」很久才给错误提示。这里 5 秒就返回失败。
     */
    public void connect(String host, int port) throws IOException {
        if (isConnected()) {
            return;
        }
        this.host = host == null || host.isBlank() ? DEFAULT_HOST : host;
        this.port = port;
        socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.connect(new InetSocketAddress(this.host, port), 5000);
        out = new BufferedOutputStream(socket.getOutputStream());
        running = true;

        readerThread = new Thread(this::readLoop, "im-client-reader");
        readerThread.setDaemon(true);
        readerThread.start();

        heartbeatTask = this::sendHeartbeat;
        heartbeatScheduler.scheduleWithFixedDelay(heartbeatTask,
                HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);

        for (ClientListener listener : listeners) {
            listener.onConnected();
        }
    }

    private void readLoop() {
        try (InputStream in = new BufferedInputStream(socket.getInputStream())) {
            FrameDecoder decoder = new FrameDecoder();
            byte[] chunk = new byte[4096];
            int read;
            while (running && (read = in.read(chunk)) != -1) {
                for (Frame frame : decoder.feed(java.util.Arrays.copyOf(chunk, read))) {
                    dispatch(frame);
                }
            }
            notifyDisconnected("服务端已关闭连接");
        } catch (ProtocolException e) {
            notifyDisconnected("协议错误：" + e.getMessage());
        } catch (IOException e) {
            notifyDisconnected(running ? "网络异常：" + e.getMessage() : "已断开连接");
        } finally {
            running = false;
        }
    }

    /** 帧回调：这里运行在读线程上，实现方若要动界面必须自己切回 EDT */
    private void dispatch(Frame frame) {
        for (ClientListener listener : listeners) {
            try {
                listener.onFrame(frame);
            } catch (RuntimeException e) {
                System.out.println("[客户端] 处理 " + frame.messageType() + " 时异常：" + e);
            }
        }
    }

    private void notifyDisconnected(String reason) {
        running = false;
        for (ClientListener listener : listeners) {
            try {
                listener.onDisconnected(reason);
            } catch (RuntimeException ignored) {
                // 单个监听器出错不影响其它监听器
            }
        }
    }

    private void sendHeartbeat() {
        if (isConnected()) {
            send(MessageType.HEARTBEAT, Map.of("time", common.TimeUtil.now()));
        }
    }

    /**
     * 发送一帧。
     * <p>
     * 未连接时直接返回 false，由上层界面提示「当前未连接」——
     * 不在这里做离线排队：客户端侧排队会让「消息到底发出去了没有」变得难以判断，
     * 而且服务端本来就承担了离线消息的职责，客户端重复排队只会造成重复投递。
     */
    public boolean send(Frame frame) {
        if (frame == null) {
            return false;
        }
        synchronized (writeLock) {
            if (!isConnected()) {
                return false;
            }
            try {
                out.write(frame.toBytes());
                out.flush();
                return true;
            } catch (IOException e) {
                notifyDisconnected("发送失败：" + e.getMessage());
                return false;
            }
        }
    }

    public boolean send(MessageType type, Map<String, String> fields) {
        return send(Frame.of(type, fields));
    }

    /** 关窗退出时调用：停心跳、关 Socket，让读线程自然结束 */
    public void close() {
        running = false;
        heartbeatScheduler.shutdownNow();
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (IOException ignored) {
            // 关闭异常无需处理
        }
    }
}
