import client.view.LoginFrame;
import client.view.UITheme;
import server.net.ChatServer;

import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;

/**
 * 程序入口：<b>一个进程里同时跑服务端与客户端</b>，双击一次即可演示。
 * <p>
 * <b>为什么要合并成一个入口？</b>
 * 课程演示最怕「先开服务端、再开客户端、忘记开哪个」这类操作失误。
 * 这里把服务端放在后台线程（守护线程）里启动，紧接着打开登录窗口：
 * 双击 jar → 服务端就绪 → 登录窗出现 → 用内置账号 alice/123456 登录 → 立刻能看到好友与群。
 * 同时保留 {@code --server-only} 参数，方便只启动服务端、再从另一台机器连过来演示真正的网络通信。
 * <p>
 * <b>端口占用的处理</b>：如果 9527 已经被前面没关掉的进程占用（演示时很常见），
 * 不要直接报错退出——退化为「让操作系统分配一个空闲端口」，客户端登录窗里的
 * 服务器下拉框会提示实际端口。这样演示永远能起来。
 * <p>
 * <b>无图形环境</b>：检测到 headless（例如在服务器/CI 上跑）时只启动服务端，
 * 不去创建 Swing 组件，否则会抛 {@code HeadlessException}。
 */
public class Main {

    public static void main(String[] args) {
        System.setProperty("file.encoding", "UTF-8");
        System.setProperty("sun.jnu.encoding", "UTF-8");
        System.setProperty("sun.stdout.encoding", "UTF-8");

        boolean serverOnly = false;
        for (String arg : args) {
            if ("--server-only".equalsIgnoreCase(arg) || "-s".equalsIgnoreCase(arg)) {
                serverOnly = true;
            }
        }

        System.out.println("==========================================================");
        System.out.println(" 即时通讯系统  ——  Java 课程设计");
        System.out.println(" Socket 长连接 · 单聊群聊 · 离线消息 · JDBC 持久化");
        System.out.println("==========================================================");

        ChatServer server = startServer();
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "im-shutdown"));

        if (serverOnly || GraphicsEnvironment.isHeadless()) {
            System.out.println("[启动] 仅服务端模式（不创建图形界面）。");
            System.out.println("[启动] 当前监听端口：" + server.boundPort());
            System.out.println("[启动] 按 Ctrl+C 结束进程（退出钩子会优雅关闭服务端）。");
            // 服务端的工作线程都是守护线程，主线程如果直接返回，JVM 会立刻退出、服务端也随之消失。
            // 因此这里让主线程阻塞住，把「进程存活」交给主线程自己维持。
            try {
                Thread.currentThread().join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return;
        }

        UITheme.install();
        final int port = server.boundPort();
        SwingUtilities.invokeLater(() -> {
            LoginFrame loginFrame = new LoginFrame();
            loginFrame.setVisible(true);
            System.out.println("[启动] 客户端登录窗已打开，服务端端口 " + port);
            System.out.println("[提示] 内置演示账号：alice / bob / carol / david，口令均为 123456");
        });
    }

    /**
     * 启动服务端：优先 9527，被占用时退化为随机端口。
     * <p>
     * 返回时端口一定已经处于监听状态（{@link ChatServer#start()} 是同步绑定），
     * 所以紧接着创建的客户端能立刻连上，不存在「客户端先连、服务端还没监听」的竞争。
     */
    private static ChatServer startServer() {
        ChatServer server = new ChatServer(ChatServer.DEFAULT_PORT);
        if (server.startQuietly()) {
            return server;
        }
        System.out.println("[启动] 端口 " + ChatServer.DEFAULT_PORT + " 不可用，改用系统分配的空闲端口");
        ChatServer fallback = new ChatServer(0);
        if (!fallback.startQuietly()) {
            System.out.println("[启动] 服务端启动失败，客户端将无法连接。请检查端口占用与防火墙。");
        }
        return fallback;
    }
}
