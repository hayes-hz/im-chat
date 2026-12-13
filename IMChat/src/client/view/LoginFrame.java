package client.view;

import client.model.ClientState;
import client.net.ChatClient;
import client.net.ClientListener;
import common.Codec;
import common.Frame;
import common.MessageType;
import common.TimeUtil;
import common.UserStatus;

import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.prefs.Preferences;

/**
 * 登录窗口：整个客户端的第一屏。
 * <p>
 * <b>课程知识点落点</b>：
 * <ul>
 *   <li>{@code JFrame} + {@code BorderLayout}/{@code GridLayout}/{@code FlowLayout} 布局；</li>
 *   <li>{@code JTextField}（用户名）、{@code JPasswordField}（密码，输入回显为圆点）；</li>
 *   <li>{@code JComboBox} + {@code ItemListener}（服务器地址预设切换）；</li>
 *   <li>{@code JCheckBox}（记住用户名）、{@code JRadioButton} + {@code ButtonGroup}（在线/隐身登录）；</li>
 *   <li>{@code ActionListener}/{@code actionPerformed}/{@code getSource()} 事件分发；</li>
 *   <li>{@code JOptionPane.showMessageDialog} 错误提示；</li>
 *   <li>{@code SwingWorker} 把「连接服务端」这种可能阻塞的操作放到后台线程，
 *       避免 5 秒的连接超时把界面卡成假死——这是 GUI + 网络程序必须处理的一点。</li>
 * </ul>
 * <b>登录成功后</b>：把已经建好的 {@link ClientState}（内含已连接的 {@link ChatClient}）
 * 交给 {@code MainFrame}，本窗口 dispose 并注销监听 —— 一条连接贯穿整个客户端生命周期，
 * 而不是每个窗口各连一次。
 */
public final class LoginFrame extends JFrame implements ActionListener, ItemListener, ClientListener {

    private static final Preferences PREFS = Preferences.userRoot().node("imchat/client");
    private static final String KEY_HOST = "host";
    private static final String KEY_USERNAME = "username";
    private static final String KEY_REMEMBER = "remember";

    private final ClientState state = new ClientState();

    private final JTextField usernameField = new JTextField(16);
    private final JPasswordField passwordField = new JPasswordField(16);
    private final JComboBox<String> serverBox = new JComboBox<>(new String[]{
            "127.0.0.1:9527", "localhost:9527", "127.0.0.1:9528", "127.0.0.1:19527"});
    private final JCheckBox rememberBox = new JCheckBox("记住用户名");
    private final JRadioButton onlineRadio = new JRadioButton("在线", true);
    private final JRadioButton invisibleRadio = new JRadioButton("隐身");
    private final JButton loginButton = new JButton("登  录");
    private final JButton registerButton = new JButton("注  册");
    private final JButton exitButton = new JButton("退  出");
    private final JLabel statusLabel = new JLabel("请输入用户名与密码后登录");

    private MainFrame mainFrame;

    public LoginFrame() {
        super("即时通讯系统 - 登录");
        buildUI();
        state.client().addListener(this);
        loadPreferences();

        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(440, 360);
        setLocationRelativeTo(null);
    }

    private void buildUI() {
        setLayout(new BorderLayout());

        JLabel banner = new JLabel("即时通讯系统", JLabel.CENTER);
        banner.setFont(UITheme.TITLE_FONT.deriveFont(Font.BOLD, 22f));
        banner.setForeground(Color.WHITE);
        banner.setOpaque(true);
        banner.setBackground(UITheme.PRIMARY);
        banner.setBorder(UITheme.padding(18, 0, 18, 0));
        add(banner, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridLayout(3, 2, 10, 12));
        form.setBorder(UITheme.padding(20, 30, 10, 30));
        form.add(new JLabel("用户名："));
        form.add(usernameField);
        form.add(new JLabel("密  码："));
        form.add(passwordField);
        form.add(new JLabel("服务器："));
        form.add(serverBox);

        JPanel options = new JPanel(new BorderLayout());
        JPanel rememberPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        rememberPanel.add(rememberBox);
        ButtonGroup statusGroup = new ButtonGroup();
        statusGroup.add(onlineRadio);
        statusGroup.add(invisibleRadio);
        JPanel statusPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        statusPanel.add(new JLabel("登录状态："));
        statusPanel.add(onlineRadio);
        statusPanel.add(invisibleRadio);
        options.add(rememberPanel, BorderLayout.WEST);
        options.add(statusPanel, BorderLayout.EAST);
        options.setBorder(UITheme.padding(0, 30, 0, 30));

        JPanel center = new JPanel(new BorderLayout());
        center.add(form, BorderLayout.CENTER);
        center.add(options, BorderLayout.SOUTH);
        add(center, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 12));
        buttons.add(loginButton);
        buttons.add(registerButton);
        buttons.add(exitButton);
        JPanel south = new JPanel(new BorderLayout());
        south.add(buttons, BorderLayout.CENTER);
        statusLabel.setBorder(UITheme.padding(0, 20, 10, 20));
        statusLabel.setForeground(UITheme.SYSTEM_TEXT);
        south.add(statusLabel, BorderLayout.SOUTH);
        add(south, BorderLayout.SOUTH);

        // 事件注册：监视器必须显式 addXxxListener，否则点了没反应（课件强调的典型错误）
        loginButton.addActionListener(this);
        registerButton.addActionListener(this);
        exitButton.addActionListener(this);
        passwordField.addActionListener(this);
        usernameField.addActionListener(this);
        rememberBox.addItemListener(this);
        serverBox.addItemListener(this);

        // 双保险：即使 UIManager 的默认字体被其它外观覆盖，这里再递归设一遍
        UITheme.applyFont(getContentPane());
    }

    private void loadPreferences() {
        usernameField.setText(PREFS.get(KEY_USERNAME, "alice"));
        serverBox.setSelectedItem(PREFS.get(KEY_HOST, "127.0.0.1:9527"));
        rememberBox.setSelected(PREFS.getBoolean(KEY_REMEMBER, true));
        passwordField.setText("123456");
    }

    // ------------------------------------------------------------------ 事件

    @Override
    public void actionPerformed(ActionEvent e) {
        Object source = e.getSource();
        if (source == exitButton) {
            state.client().close();
            dispose();
            System.exit(0);
        } else if (source == registerButton) {
            openRegisterDialog();
        } else if (source == loginButton || source == passwordField || source == usernameField) {
            doLogin();
        }
    }

    /** ItemListener：用到「选择变化」语义的事件都走这里，和 ActionListener 明确分工 */
    @Override
    public void itemStateChanged(ItemEvent e) {
        if (e.getSource() == rememberBox) {
            if (!rememberBox.isSelected()) {
                PREFS.put(KEY_USERNAME, "");
            }
        } else if (e.getSource() == serverBox && e.getStateChange() == ItemEvent.SELECTED) {
            statusLabel.setText("服务器已切换为 " + serverBox.getSelectedItem());
        }
    }

    private void openRegisterDialog() {
        String endpoint = String.valueOf(serverBox.getSelectedItem());
        connectIfNeeded(endpoint, () -> {
            RegisterDialog dialog = new RegisterDialog(this, state);
            dialog.setVisible(true);
            dialog.detach();
        });
    }

    private void doLogin() {
        String username = usernameField.getText().trim();
        String password = new String(passwordField.getPassword());
        if (username.isEmpty() || password.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请填写用户名与密码", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        loginButton.setEnabled(false);
        loginButton.setText("连接中…");
        statusLabel.setText("正在连接 " + serverBox.getSelectedItem() + " …");

        String endpoint = String.valueOf(serverBox.getSelectedItem());
        connectIfNeeded(endpoint, () -> {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("username", username);
            fields.put("password", password);
            fields.put("status", onlineRadio.isSelected() ? UserStatus.ONLINE : UserStatus.INVISIBLE);
            fields.put("client", "desktop");
            fields.put("time", TimeUtil.now());
            state.setStatus(onlineRadio.isSelected() ? UserStatus.ONLINE : UserStatus.INVISIBLE);
            state.client().send(MessageType.LOGIN_REQ, fields);
            statusLabel.setText("已发送登录请求，等待服务端应答…");
        });
    }

    /**
     * 必要时先建立连接。
     * <p>
     * 用 {@link SwingWorker#doInBackground()} 执行阻塞的连接，
     * {@code done()} 在 EDT 里回调，这样「等待 5 秒超时」期间界面依然可响应。
     */
    private void connectIfNeeded(String endpoint, Runnable afterConnected) {
        if (state.client().isConnected()) {
            afterConnected.run();
            return;
        }
        String host = ChatClient.DEFAULT_HOST;
        int port = serverPort();
        if (endpoint != null && endpoint.contains(":")) {
            String[] parts = endpoint.split(":", 2);
            host = parts[0].trim();
            try {
                port = Integer.parseInt(parts[1].trim());
            } catch (NumberFormatException ignored) {
                // 端口写错就用默认端口，连接失败时用户会看到明确提示
            }
        }
        final String finalHost = host;
        final int finalPort = port;
        new SwingWorker<Boolean, Void>() {
            private String error = "";

            @Override
            protected Boolean doInBackground() {
                try {
                    state.client().connect(finalHost, finalPort);
                    return true;
                } catch (Exception e) {
                    error = e.getMessage();
                    return false;
                }
            }

            @Override
            protected void done() {
                try {
                    if (Boolean.TRUE.equals(get())) {
                        statusLabel.setText("已连接 " + finalHost + ":" + finalPort);
                        PREFS.put(KEY_HOST, finalHost + ":" + finalPort);
                        afterConnected.run();
                    } else {
                        resetLoginButton();
                        statusLabel.setText("连接失败：" + error);
                        JOptionPane.showMessageDialog(LoginFrame.this,
                                "无法连接服务端 " + finalHost + ":" + finalPort + "\n" + error,
                                "连接失败", JOptionPane.ERROR_MESSAGE);
                    }
                } catch (Exception e) {
                    resetLoginButton();
                    System.out.println("[登录] 连接回调异常：" + e);
                }
            }
        }.execute();
    }

    private int serverPort() {
        return server.net.ChatServer.DEFAULT_PORT;
    }

    private void resetLoginButton() {
        loginButton.setEnabled(true);
        loginButton.setText("登  录");
    }

    // ------------------------------------------------------------------ 网络回调

    @Override
    public void onFrame(Frame frame) {
        if (frame.messageType() != MessageType.LOGIN_RESP) {
            return;
        }
        Map<String, String> fields = frame.fields();
        boolean ok = Codec.getBool(fields, "ok", false);
        String message = Codec.get(fields, "message", "");
        SwingUtilities.invokeLater(() -> {
            if (!ok) {
                resetLoginButton();
                statusLabel.setText("登录失败：" + message);
                JOptionPane.showMessageDialog(this, message, "登录失败", JOptionPane.ERROR_MESSAGE);
                return;
            }
            String nickname = Codec.get(fields, "nickname", usernameField.getText().trim());
            state.bindUser(usernameField.getText().trim(), nickname, Codec.get(fields, "avatar", ""));
            state.setStatus(Codec.get(fields, "status", state.status()));
            if (rememberBox.isSelected()) {
                PREFS.put(KEY_USERNAME, state.username());
                PREFS.putBoolean(KEY_REMEMBER, true);
            }
            statusLabel.setText("登录成功，正在打开主窗口…");
            openMainFrame();
        });
    }

    private void openMainFrame() {
        if (mainFrame == null) {
            mainFrame = new MainFrame(state);
        }
        mainFrame.setVisible(true);
        mainFrame.requestInitialData();
        state.client().removeListener(this);
        dispose();
    }

    @Override
    public void onDisconnected(String reason) {
        SwingUtilities.invokeLater(() -> {
            resetLoginButton();
            statusLabel.setText("连接已断开：" + reason);
        });
    }
}
