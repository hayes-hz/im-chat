import client.model.ClientState;
import client.model.ConversationTarget;
import client.view.ChatFrame;
import client.view.LoginFrame;
import client.view.MainFrame;
import common.MessageType;
import common.UserStatus;
import server.net.ChatServer;

import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 报告截图工具：自动跑一遍「启动服务端 → 登录窗口 → 主界面 → 单聊会话」，
 * 把每个阶段的真实界面离屏渲染成 PNG，供报告「4.4.2 运行效果」一节使用。
 * <p>
 * 与 ShotTool 同样的思路：把窗口内容绘制到 BufferedImage，而不是抓屏，
 * 避免把压在窗口上的其它窗口拍进来，且无显示设备时同样可用。
 * <p>
 * 运行：
 * {@code java -Dfile.encoding=UTF-8 -cp "IMChat/out/production/IMChat;lib/*;tools/out" ReportShot}
 */
public class ReportShot {

    private static final String OUTPUT_DIR = "docs/images";

    private static JFrame current;

    public static void main(String[] args) throws Exception {
        File dir = new File(OUTPUT_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建输出目录：" + dir.getAbsolutePath());
        }

        // 1. 先起服务端（与 Main 相同的策略：9527 优先，被占用退化为随机端口）
        ChatServer server = new ChatServer(ChatServer.DEFAULT_PORT);
        if (!server.startQuietly()) {
            System.out.println("[截图] 端口 " + ChatServer.DEFAULT_PORT + " 被占用，改用随机端口");
            server = new ChatServer(0);
            if (!server.startQuietly()) {
                throw new IllegalStateException("服务端启动失败，无法截图");
            }
        }
        final int port = server.boundPort();
        System.out.println("[截图] 服务端已就绪，端口 " + port);

        // 2. 登录窗口（固定尺寸：部分远程/虚拟显示环境会把所有窗口强制最大化，
        //    setResizable(false) 可保持窗口按设计尺寸 440x360 显示）
        final LoginFrame[] login = new LoginFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            login[0] = new LoginFrame();
            login[0].setResizable(false);
            login[0].setVisible(true);
        });
        pause(1200);
        capture(login[0], "fig4-1_登录窗口.png");

        // 3. 以 alice 登录（走真实协议），打开主窗口
        ClientState alice = new ClientState();
        alice.client().connect("127.0.0.1", port);
        Map<String, String> loginFields = new LinkedHashMap<>();
        loginFields.put("username", "alice");
        loginFields.put("password", "123456");
        loginFields.put("status", UserStatus.ONLINE);
        alice.client().send(MessageType.LOGIN_REQ, loginFields);
        pause(900);
        // 与 LoginFrame 收到 LOGIN_RESP 后的动作一致：绑定当前用户
        alice.bindUser("alice", "爱丽丝", "");
        alice.setStatus(UserStatus.ONLINE);

        final MainFrame[] main = new MainFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            main[0] = new MainFrame(alice);
            main[0].setExtendedState(JFrame.MAXIMIZED_BOTH);
            main[0].setVisible(true);
            main[0].requestInitialData();
            login[0].dispose();
        });
        pause(1800);
        capture(main[0], "fig4-2_主界面.png");

        // 4. carol 也上线（第二个客户端，纯后台）。先用真实协议跑一段往返消息，
        //    再打开会话窗口加载最新一页 —— 窗口里显示的就是真实落库的聊天记录
        ClientState carol = new ClientState();
        carol.client().connect("127.0.0.1", port);
        Map<String, String> carolLogin = new LinkedHashMap<>();
        carolLogin.put("username", "carol");
        carolLogin.put("password", "123456");
        carolLogin.put("status", UserStatus.ONLINE);
        carol.client().send(MessageType.LOGIN_REQ, carolLogin);
        pause(900);

        Map<String, String> msg1 = new LinkedHashMap<>();
        msg1.put("to", "alice");
        msg1.put("content", "爱丽丝，单聊和群聊都联调通了，你那边呢？");
        msg1.put("type", "TEXT");
        carol.client().send(MessageType.CHAT_SEND_REQ, msg1);
        pause(400);

        Map<String, String> msg2 = new LinkedHashMap<>();
        msg2.put("to", "carol");
        msg2.put("content", "也都通了，离线补投我再跑一遍自测就交。");
        msg2.put("type", "TEXT");
        alice.client().send(MessageType.CHAT_SEND_REQ, msg2);
        // 本地回显：与 ChatPanel.send 在真实界面里的回显动作一致
        SwingUtilities.invokeAndWait(() -> alice.appendHistory(alice.keyOfUser("carol"),
                new common.Message(0, "alice", "carol", 0,
                        "也都通了，离线补投我再跑一遍自测就交。", common.Message.TYPE_TEXT,
                        true, false, common.TimeUtil.now())));
        pause(400);

        Map<String, String> msg3 = new LinkedHashMap<>();
        msg3.put("to", "alice");
        msg3.put("content", "好，那我把运行截图整理进报告。");
        msg3.put("type", "TEXT");
        carol.client().send(MessageType.CHAT_SEND_REQ, msg3);
        pause(700);

        final ChatFrame[] chat = new ChatFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            chat[0] = new ChatFrame(alice, ConversationTarget.ofUser("carol", "卡罗尔"));
            chat[0].setResizable(false);
            chat[0].setLocationRelativeTo(main[0]);
            chat[0].setVisible(true);
        });
        pause(1500);

        capture(chat[0], "fig4-3_单聊会话窗口.png");

        alice.client().close();
        carol.client().close();
        System.out.println("截图完成，输出目录：" + dir.getAbsolutePath());
        System.exit(0);
    }

    /** 把当前窗口内容离屏渲染成 PNG */
    private static void capture(JFrame frame, String fileName) throws Exception {
        final BufferedImage[] image = new BufferedImage[1];
        SwingUtilities.invokeAndWait(() -> {
            int width = Math.max(frame.getRootPane().getWidth(), 1);
            int height = Math.max(frame.getRootPane().getHeight(), 1);
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            frame.getRootPane().paint(g);
            g.dispose();
            image[0] = img;
        });
        File target = new File(OUTPUT_DIR, fileName);
        ImageIO.write(image[0], "png", target);
        System.out.println("  已保存 " + target.getPath()
                + "  (" + image[0].getWidth() + "x" + image[0].getHeight() + ")");
        current = frame;
    }

    private static void pause(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }
}
