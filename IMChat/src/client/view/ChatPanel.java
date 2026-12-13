package client.view;

import client.model.ClientState;
import client.model.ConversationTarget;
import common.Codec;
import common.FileNames;
import common.Message;
import common.MessageType;
import common.TimeUtil;
import common.UserStatus;

import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.io.File;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 会话面板：一个联系人（或一个群）的聊天窗口内容，挂在主窗口的 {@code JTabbedPane} 里。
 * <p>
 * <b>课程知识点落点</b>：{@code JTextArea} + {@code JScrollPane}（聊天记录区）、
 * {@code JComboBox} + {@code ItemListener}（消息类型切换并联动）、
 * {@code JCheckBox}（自动滚动）、{@code JRadioButton} + {@code ButtonGroup}（回车发送 / 按钮发送）、
 * {@code JTextField} 回车即发送（{@code ActionListener} 也能由文本框触发）、
 * {@code JFileChooser}（选择要发送的文件）、{@code JOptionPane}（发送结果提示）。
 * <p>
 * <b>为什么把「历史加载」与「实时消息」都收敛到 {@link ClientState}？</b>
 * 面板自己不持有消息列表，只从模型里读出来渲染。这样切到历史查询窗口、
 * 或者同一个会话被两个面板复用（例如主窗口标签页 + 独立 ChatFrame）时，
 * 数据是同一份，不会出现两个窗口消息不一致的怪现象。
 * <p>
 * <b>线程</b>：本类的所有公开方法都假定在 EDT 上被调用（由 MainFrame 负责切换线程），
 * 因此内部直接用 {@code SwingUtilities.invokeLater} 保证「无论如何都在 EDT 上刷新」。
 */
public final class ChatPanel extends JPanel implements ActionListener, ItemListener {

    /** 每页加载的历史消息条数，与分页器默认值一致 */
    public static final int PAGE_SIZE = 20;

    private final ClientState state;
    private final ConversationTarget target;

    private final JLabel headerLabel = new JLabel();
    private final JLabel subHeaderLabel = new JLabel();
    private final JTextArea historyArea = new JTextArea();
    private final JTextField inputField = new JTextField();
    private final JComboBox<String> typeBox = new JComboBox<>(new String[]{"文本消息", "图片/文件说明"});
    private final JCheckBox autoScrollBox = new JCheckBox("自动滚动到底部", true);
    private final JRadioButton enterToSend = new JRadioButton("回车发送", true);
    private final JRadioButton buttonToSend = new JRadioButton("点按钮发送");
    private final JButton sendButton = new JButton("发送");
    private final JButton fileButton = new JButton("发送文件");
    private final JButton earlierButton = new JButton("加载更早");
    private final JLabel receiptLabel = new JLabel(" ");

    /** 当前已加载到第几页（用于「加载更早」翻页） */
    private int loadedPage = 1;
    private boolean loading;

    public ChatPanel(ClientState state, ConversationTarget target) {
        this.state = state;
        this.target = target;
        buildUI();
        renderAll();
    }

    public ConversationTarget target() {
        return target;
    }

    public String key() {
        return state.keyOf(target);
    }

    // ------------------------------------------------------------------ 界面

    private void buildUI() {
        setLayout(new BorderLayout());
        setBackground(UITheme.BACKGROUND);

        headerLabel.setText(target.title());
        headerLabel.setFont(UITheme.TITLE_FONT);
        subHeaderLabel.setForeground(UITheme.SYSTEM_TEXT);
        subHeaderLabel.setText(target.isGroup() ? "群聊" : "私聊会话");
        JPanel header = new JPanel(new BorderLayout());
        header.add(headerLabel, BorderLayout.WEST);
        header.add(subHeaderLabel, BorderLayout.SOUTH);
        header.setBorder(UITheme.padding(10, 12, 6, 12));
        add(header, BorderLayout.NORTH);

        // 聊天记录区：JTextArea 不可编辑，放进 JScrollPane 才有滚动条
        historyArea.setEditable(false);
        historyArea.setLineWrap(true);
        historyArea.setWrapStyleWord(true);
        historyArea.setFont(UITheme.CHAT_FONT);
        historyArea.setBackground(Color.WHITE);
        JScrollPane scrollPane = new JScrollPane(historyArea);
        scrollPane.setBorder(UITheme.titledBorder("聊天记录"));
        add(scrollPane, BorderLayout.CENTER);

        // 发送区：北侧选项行 + 中间输入框 + 东侧按钮，三层 BorderLayout 嵌套演示布局组合
        JPanel optionsRow = new JPanel(new BorderLayout());
        JPanel leftOptions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        leftOptions.add(new JLabel("消息类型："));
        leftOptions.add(typeBox);
        leftOptions.add(autoScrollBox);
        ButtonGroup sendGroup = new ButtonGroup();
        sendGroup.add(enterToSend);
        sendGroup.add(buttonToSend);
        JPanel rightOptions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        rightOptions.add(enterToSend);
        rightOptions.add(buttonToSend);
        optionsRow.add(leftOptions, BorderLayout.WEST);
        optionsRow.add(rightOptions, BorderLayout.EAST);

        JPanel inputRow = new JPanel(new BorderLayout(8, 0));
        inputRow.add(inputField, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(earlierButton);
        buttons.add(fileButton);
        buttons.add(sendButton);
        inputRow.add(buttons, BorderLayout.EAST);

        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(UITheme.padding(4, 12, 8, 12));
        south.add(optionsRow, BorderLayout.NORTH);
        south.add(inputRow, BorderLayout.CENTER);
        receiptLabel.setForeground(UITheme.SYSTEM_TEXT);
        receiptLabel.setFont(UITheme.UI_FONT.deriveFont(Font.PLAIN, 12f));
        south.add(receiptLabel, BorderLayout.SOUTH);
        add(south, BorderLayout.SOUTH);

        sendButton.addActionListener(this);
        fileButton.addActionListener(this);
        earlierButton.addActionListener(this);
        inputField.addActionListener(this);
        typeBox.addItemListener(this);
        autoScrollBox.addItemListener(this);

        // 群聊目前不提供服务端文件转发，按钮置灰并把原因写进提示，比点了没反应友好
        if (target.isGroup()) {
            fileButton.setEnabled(false);
            fileButton.setToolTipText("群文件传输暂未开放，请在私聊中使用");
        }
        UITheme.applyFont(this);
    }

    // ------------------------------------------------------------------ 事件

    @Override
    public void actionPerformed(ActionEvent e) {
        Object source = e.getSource();
        if (source == sendButton || source == inputField) {
            // 单选按钮决定「回车」到底发不发：选「点按钮发送」时，回车只换行不发送
            if (source == inputField && !enterToSend.isSelected()) {
                inputField.setText(inputField.getText() + "\n");
                return;
            }
            sendText();
        } else if (source == fileButton) {
            sendFile();
        } else if (source == earlierButton) {
            loadEarlierPage();
        }
    }

    @Override
    public void itemStateChanged(ItemEvent e) {
        if (e.getSource() == typeBox && e.getStateChange() == ItemEvent.SELECTED) {
            // 选择「图片/文件说明」时给出提示，避免用户以为能直接粘贴图片
            String selected = String.valueOf(typeBox.getSelectedItem());
            if (selected != null && selected.startsWith("图片")) {
                receiptLabel.setText("提示：图片请用「发送文件」选择本机图片，接收方会自动保存");
            }
        } else if (e.getSource() == autoScrollBox) {
            if (autoScrollBox.isSelected()) {
                scrollToBottom();
            }
        }
    }

    // ------------------------------------------------------------------ 发送

    private void sendText() {
        String text = inputField.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        if (!state.client().isConnected()) {
            JOptionPane.showMessageDialog(this, "尚未连接服务端", "发送失败", JOptionPane.ERROR_MESSAGE);
            return;
        }
        String msgType = "图片/文件说明".equals(typeBox.getSelectedItem())
                ? Message.TYPE_IMAGE : Message.TYPE_TEXT;
        String clientId = state.username() + "-" + System.nanoTime();

        if (target.isGroup()) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("groupId", String.valueOf(target.groupId()));
            fields.put("content", text);
            fields.put("type", msgType);
            fields.put("clientId", clientId);
            state.client().send(MessageType.GROUP_MSG_REQ, fields);
        } else {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("to", target.peer());
            fields.put("content", text);
            fields.put("type", msgType);
            fields.put("clientId", clientId);
            state.client().send(MessageType.CHAT_SEND_REQ, fields);
        }

        // 本地立即回显：等服务器回执再显示会有肉眼可见的延迟，聊天体验差
        Message echo = new Message(0, state.username(), target.peer(), target.groupId(),
                text, msgType, false, false, TimeUtil.now());
        state.appendHistory(key(), echo);
        appendMessage(echo);
        inputField.setText("");
        receiptLabel.setText("正在发送…");
    }

    private void sendFile() {
        if (target.isGroup()) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("选择要发送的文件（不超过 4MB）");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        try {
            byte[] data = Files.readAllBytes(file.toPath());
            if (data.length > 4L * 1024 * 1024) {
                JOptionPane.showMessageDialog(this, "文件超过 4MB，请选择更小的文件", "提示",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("to", target.peer());
            fields.put("fileName", file.getName());
            fields.put("fileSize", String.valueOf(data.length));
            fields.put("data", FileNames.toBase64(data));
            state.client().send(MessageType.FILE_SEND_REQ, fields);
            appendSystem("已发送文件 " + file.getName() + "（" + FileNames.readableSize(data.length) + "）");
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "读取文件失败：" + ex.getMessage(), "错误",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    // ------------------------------------------------------------------ 加载与渲染

    /** 加载最新一页历史（打开会话时调用） */
    public void loadLatestPage() {
        loadedPage = 1;
        requestHistory(1, false);
    }

    /** 「加载更早」：再往前翻一页，并把结果合并到已有记录前面 */
    private void loadEarlierPage() {
        loadedPage++;
        requestHistory(loadedPage, true);
    }

    private void requestHistory(int page, boolean prepend) {
        if (loading) {
            return;
        }
        loading = true;
        earlierButton.setEnabled(false);
        receiptLabel.setText("正在加载第 " + page + " 页历史…");
        Map<String, String> fields = new LinkedHashMap<>(target.toQueryFields());
        fields.put("page", String.valueOf(page));
        fields.put("pageSize", String.valueOf(PAGE_SIZE));
        fields.put("prepend", Codec.bool(prepend));
        fields.put("source", "chat");
        state.client().send(MessageType.HISTORY_REQ, fields);
    }

    /** 收到 HISTORY_RESP 后由 MainFrame 调用 */
    public void onHistoryResponse(List<Message> newestFirst, int page, int pages, boolean prepend) {
        loading = false;
        earlierButton.setEnabled(page < pages);
        receiptLabel.setText("第 " + page + "/" + Math.max(pages, 1) + " 页，共 " + pages + " 页");
        if (prepend) {
            state.prependHistory(key(), newestFirst);
        } else {
            state.setHistory(key(), newestFirst);
        }
        renderAll();
    }

    /** 收到实时消息后由 MainFrame 调用 */
    public void onIncomingMessage(Message message) {
        appendMessage(message);
    }

    public void renderAll() {
        List<Message> messages = state.history(key());
        StringBuilder builder = new StringBuilder();
        String lastDay = "";
        for (Message message : messages) {
            String day = TimeUtil.dayOf(message.createdAt());
            if (!day.equals(lastDay)) {
                builder.append("———— ").append(day).append(" ————\n");
                lastDay = day;
            }
            builder.append(format(message)).append('\n');
        }
        if (messages.isEmpty()) {
            builder.append("(暂无消息，发送第一条打破沉默吧)");
        }
        historyArea.setText(builder.toString());
        scrollToBottom();
    }

    private void appendMessage(Message message) {
        String day = TimeUtil.dayOf(message.createdAt());
        String current = historyArea.getText();
        StringBuilder builder = new StringBuilder(current);
        if (!current.contains("———— " + day + " ————")) {
            builder.append("———— ").append(day).append(" ————\n");
        }
        builder.append(format(message)).append('\n');
        historyArea.setText(builder.toString());
        scrollToBottom();
    }

    /** 消息渲染：自己发的加前缀「我」，群消息带上发送者 */
    private String format(Message message) {
        String who;
        if (state.username().equals(message.fromUser())) {
            who = "我";
        } else if (message.isGroupMessage()) {
            who = message.fromUser();
        } else {
            who = message.fromUser();
        }
        String prefix = Message.TYPE_FILE.equals(message.msgType()) ? "[文件] " : "";
        return "[" + TimeUtil.timeOf(message.createdAt()) + "] " + who + "：" + prefix + message.content();
    }

    /** 追加一条系统提示（发送文件、状态变化等） */
    public void appendSystem(String text) {
        receiptLabel.setText(text);
        appendTextLine("*** " + text + " ***");
    }

    /** 追加一段原始文本（接收文件保存结果等） */
    public void appendTextLine(String line) {
        historyArea.append(line + "\n");
        scrollToBottom();
    }

    public void setReceipt(String text) {
        receiptLabel.setText(text == null || text.isBlank() ? " " : text);
    }

    /** 更新副标题（在线状态 / 群成员数） */
    public void setSubTitle(String text) {
        subHeaderLabel.setText(text);
    }

    /** 收到好友状态推送时刷新标题颜色提示 */
    public void updatePeerStatus(String status) {
        if (!target.isGroup()) {
            subHeaderLabel.setText(UserStatus.visibleAsOnline(status) ? "在线" : "离线");
            headerLabel.setForeground(UITheme.colorOfStatus(status));
        }
    }

    private void scrollToBottom() {
        if (autoScrollBox.isSelected()) {
            SwingUtilities.invokeLater(() -> historyArea.setCaretPosition(historyArea.getDocument().getLength()));
        }
    }
}
