package client.view;

import client.model.ClientState;
import client.net.ClientListener;
import common.Codec;
import common.Frame;
import common.MessageType;

import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 注册对话框。
 * <p>
 * <b>为什么注册要做成模态对话框而不是第二个窗口？</b>
 * 注册是登录流程的「子任务」：用户要么注册完回来登录，要么取消回到登录框。
 * 模态对话框（{@code setModal(true)}）能保证输入框不会被误点丢失焦点，
 * 也让「取消」语义天然成立（用户不注册也能继续登录）。
 * <p>
 * <b>MVC 体现</b>：本类只采集输入并发送 {@link MessageType#REGISTER_REQ}，
 * 真正的校验在服务端（{@link server.handler.RequestDispatcher}），
 * 本类只负责展示结果——同一套校验规则不会在客户端与服务端写成两份而走样。
 * 客户端这里只做「两次密码是否一致」这种纯界面级校验。
 */
public final class RegisterDialog extends JDialog implements ActionListener, ClientListener {

    private final ClientState state;
    private final JTextField usernameField = new JTextField(16);
    private final JTextField nicknameField = new JTextField(16);
    private final JPasswordField passwordField = new JPasswordField(16);
    private final JPasswordField confirmField = new JPasswordField(16);
    private final JRadioButton normalUser = new JRadioButton("普通用户", true);
    private final JRadioButton adminUser = new JRadioButton("班级管理员");
    private final JButton registerButton = new JButton("注册");
    private final JButton cancelButton = new JButton("取消");

    public RegisterDialog(JFrame owner, ClientState state) {
        super(owner, "注册新账号", true);
        this.state = state;
        buildUI();
        state.client().addListener(this);
        setSize(420, 330);
        setLocationRelativeTo(owner);
    }

    private void buildUI() {
        JPanel form = new JPanel(new GridLayout(5, 2, 8, 10));
        form.setBorder(UITheme.padding(16, 20, 8, 20));
        form.add(new JLabel("用户名："));
        form.add(usernameField);
        form.add(new JLabel("昵称："));
        form.add(nicknameField);
        form.add(new JLabel("密码："));
        form.add(passwordField);
        form.add(new JLabel("确认密码："));
        form.add(confirmField);

        // JRadioButton + ButtonGroup 演示：单选互斥
        ButtonGroup roleGroup = new ButtonGroup();
        roleGroup.add(normalUser);
        roleGroup.add(adminUser);
        JPanel rolePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        rolePanel.add(normalUser);
        rolePanel.add(adminUser);
        form.add(new JLabel("账号类型："));
        form.add(rolePanel);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 10));
        buttons.add(registerButton);
        buttons.add(cancelButton);

        registerButton.addActionListener(this);
        cancelButton.addActionListener(this);
        usernameField.addActionListener(this);
        confirmField.addActionListener(this);

        JLabel header = new JLabel("注册后可立即返回登录。用户名 3~20 位，密码至少 6 位。");
        header.setBorder(UITheme.padding(12, 20, 0, 20));

        setLayout(new BorderLayout());
        add(header, BorderLayout.NORTH);
        add(form, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);
        UITheme.applyFont(getContentPane());
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        Object source = e.getSource();
        if (source == cancelButton) {
            dispose();
            return;
        }
        if (source == registerButton || source == confirmField || source == usernameField) {
            submit();
        }
    }

    private void submit() {
        String username = usernameField.getText().trim();
        String nickname = nicknameField.getText().trim();
        String password = new String(passwordField.getPassword());
        String confirm = new String(confirmField.getPassword());

        if (username.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请填写用户名", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (password.length() < 6) {
            JOptionPane.showMessageDialog(this, "密码至少 6 位", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!password.equals(confirm)) {
            JOptionPane.showMessageDialog(this, "两次输入的密码不一致", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!state.client().isConnected()) {
            JOptionPane.showMessageDialog(this, "尚未连接服务端，请先返回登录窗口连接", "提示",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("username", username);
        fields.put("nickname", nickname.isEmpty() ? username : nickname);
        fields.put("password", password);
        fields.put("role", adminUser.isSelected() ? "ADMIN" : "USER");
        state.client().send(MessageType.REGISTER_REQ, fields);

        registerButton.setEnabled(false);
        registerButton.setText("正在提交…");
    }

    @Override
    public void onFrame(Frame frame) {
        if (frame.messageType() != MessageType.REGISTER_RESP) {
            return;
        }
        Map<String, String> fields = frame.fields();
        boolean ok = Codec.getBool(fields, "ok", false);
        String message = Codec.get(fields, "message", "");
        SwingUtilities.invokeLater(() -> {
            registerButton.setEnabled(true);
            registerButton.setText("注册");
            JOptionPane.showMessageDialog(this, message, ok ? "注册成功" : "注册失败",
                    ok ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
            if (ok) {
                dispose();
            }
        });
    }

    /** 关窗时注销监听，避免登录窗口一直收到转发来的注册应答 */
    public void detach() {
        state.client().removeListener(this);
    }
}
