package client.view;

import client.model.ClientState;
import client.model.ConversationTarget;
import client.net.ClientListener;
import common.Codec;
import common.FileNames;
import common.Frame;
import common.Friend;
import common.Message;
import common.MessageType;
import common.TimeUtil;
import common.UserStatus;

import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 主窗口：登录成功后的总控界面，同时承担 <b>MVC 里的 Controller</b> 角色。
 * <p>
 * <b>它做三件事</b>：
 * <ol>
 *   <li><b>布局</b>：菜单条（{@code JMenuBar}/{@code JMenu}/{@code JMenuItem}）、
 *       左栏好友列表（{@link FriendListPanel}）、中间会话区（{@code JTabbedPane}）、
 *       底部状态栏（{@code JComboBox} 切换在线状态）；</li>
 *   <li><b>路由</b>：作为唯一注册到 {@code ChatClient} 的监听器，把每个服务端帧
 *       分发给对应的视图（会话标签页 / 群管理窗 / 历史查询窗 / 搜索窗）；</li>
 *   <li><b>状态同步</b>：收到帧后先更新 {@link ClientState}（模型），再让视图刷新，
 *       保证「模型是唯一数据来源」，避免两个窗口各存一份数据导致不一致。</li>
 * </ol>
 * <b>线程规则</b>：{@link #onFrame} 在读线程上被调用，因此它只做「切回 EDT」这一件事；
 * 所有真正改界面的逻辑都在 {@code SwingUtilities.invokeLater} 里执行。
 * 这是 Swing + 网络程序最容易出错的地方，也是本类刻意保持的纪律。
 */
public final class MainFrame extends JFrame
        implements ClientListener, FriendListPanel.Callback, ActionListener, ItemListener {

    private final ClientState state;

    private final FriendListPanel friendPanel;
    private final JTabbedPane conversationTabs = new JTabbedPane();
    private final Map<String, ChatPanel> panels = new ConcurrentHashMap<>();
    private final JLabel userLabel = new JLabel();
    private final JLabel connectionLabel = new JLabel("已连接");
    private final JLabel serverLabel = new JLabel(" ");
    private final JComboBox<String> statusBox = new JComboBox<>(new String[]{"在线", "忙碌", "隐身", "离线"});
    private final JMenuItem requestMenuItem = new JMenuItem("待处理好友申请");
    private final List<String> receivedFiles = new ArrayList<>();
    private final List<String> sentFiles = new ArrayList<>();

    private GroupFrame groupFrame;
    private HistoryFrame historyFrame;
    private SearchUserDialog searchDialog;
    /** 最近一次进入主窗口时收到的待处理申请数（菜单上显示用） */
    private int pendingRequests;

    public MainFrame(ClientState state) {
        super("即时通讯系统 - " + state.nickname());
        this.state = state;
        this.friendPanel = new FriendListPanel(state, this);

        buildUI();
        state.client().addListener(this);

        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                exitApplication();
            }
        });
        setSize(1040, 700);
        setLocationRelativeTo(null);
    }

    // ------------------------------------------------------------------ 界面搭建

    private void buildUI() {
        setJMenuBar(buildMenuBar());

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, friendPanel, conversationTabs);
        split.setResizeWeight(0.26);
        split.setDividerLocation(280);
        add(split, BorderLayout.CENTER);

        conversationTabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        conversationTabs.addChangeListener(new ChangeListener() {
            @Override
            public void stateChanged(ChangeEvent e) {
                ChatPanel panel = currentPanel();
                if (panel != null) {
                    state.clearUnread(panel.key());
                    refreshTabTitles();
                }
            }
        });

        JPanel statusBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 14, 6));
        userLabel.setText("当前用户：" + state.nickname() + "（" + state.username() + "）");
        userLabel.setForeground(UITheme.PRIMARY);
        statusBar.add(userLabel);
        statusBar.add(new JLabel("我的状态："));
        statusBar.add(statusBox);
        connectionLabel.setForeground(UITheme.ONLINE);
        statusBar.add(connectionLabel);
        serverLabel.setForeground(UITheme.SYSTEM_TEXT);
        statusBar.add(serverLabel);
        add(statusBar, BorderLayout.SOUTH);

        statusBox.addItemListener(this);
        UITheme.applyFont(getContentPane());
    }

    private JMenuBar buildMenuBar() {
        JMenuBar menuBar = new JMenuBar();

        JMenu fileMenu = new JMenu("文件");
        JMenuItem newChat = new JMenuItem("新建会话");
        JMenuItem floatWindow = new JMenuItem("在新窗口打开当前会话");
        JMenuItem refresh = new JMenuItem("刷新好友与群列表");
        JMenuItem logout = new JMenuItem("退出登录");
        JMenuItem exit = new JMenuItem("退出程序");
        newChat.addActionListener(this);
        floatWindow.addActionListener(this);
        refresh.addActionListener(this);
        logout.addActionListener(this);
        exit.addActionListener(this);
        fileMenu.add(newChat);
        fileMenu.add(floatWindow);
        fileMenu.add(refresh);
        fileMenu.addSeparator();
        fileMenu.add(logout);
        fileMenu.add(exit);

        JMenu friendMenu = new JMenu("好友");
        JMenuItem searchUser = new JMenuItem("搜索用户");
        JMenuItem addFriend = new JMenuItem("添加好友");
        requestMenuItem.setText("待处理好友申请");
        JMenuItem refreshFriends = new JMenuItem("刷新好友列表");
        JMenuItem friendGroup = new JMenuItem("修改好友分组");
        searchUser.addActionListener(this);
        addFriend.addActionListener(this);
        requestMenuItem.addActionListener(this);
        refreshFriends.addActionListener(this);
        friendGroup.addActionListener(this);
        friendMenu.add(searchUser);
        friendMenu.add(addFriend);
        friendMenu.add(requestMenuItem);
        friendMenu.add(refreshFriends);
        friendMenu.addSeparator();
        friendMenu.add(friendGroup);

        JMenu groupMenu = new JMenu("群组");
        JMenuItem createGroup = new JMenuItem("创建群");
        JMenuItem manageGroup = new JMenuItem("群管理");
        createGroup.addActionListener(this);
        manageGroup.addActionListener(this);
        groupMenu.add(createGroup);
        groupMenu.add(manageGroup);

        JMenu recordMenu = new JMenu("记录");
        JMenuItem history = new JMenuItem("聊天记录查询");
        JMenuItem fileRecords = new JMenuItem("文件传输记录");
        history.addActionListener(this);
        fileRecords.addActionListener(this);
        recordMenu.add(history);
        recordMenu.add(fileRecords);

        JMenu helpMenu = new JMenu("帮助");
        JMenuItem usage = new JMenuItem("使用说明");
        JMenuItem about = new JMenuItem("关于");
        JMenuItem changeProfile = new JMenuItem("修改昵称");
        usage.addActionListener(this);
        about.addActionListener(this);
        changeProfile.addActionListener(this);
        helpMenu.add(changeProfile);
        helpMenu.add(usage);
        helpMenu.add(about);

        menuBar.add(fileMenu);
        menuBar.add(friendMenu);
        menuBar.add(groupMenu);
        menuBar.add(recordMenu);
        menuBar.add(helpMenu);
        return menuBar;
    }

    /** 登录成功后由 LoginFrame 调用：拉取好友与群列表 */
    public void requestInitialData() {
        state.client().send(MessageType.FRIEND_LIST_REQ, Map.of("owner", state.username()));
        state.client().send(MessageType.GROUP_LIST_REQ, Map.of("owner", state.username()));
        friendPanel.refresh();
    }

    // ------------------------------------------------------------------ 菜单与按钮事件

    @Override
    public void actionPerformed(ActionEvent e) {
        String command = e.getActionCommand();
        switch (command) {
            case "新建会话" -> askAndOpenConversation();
            case "在新窗口打开当前会话" -> openCurrentInFloatWindow();
            case "刷新好友与群列表" -> requestInitialData();
            case "退出登录" -> logout();
            case "退出程序" -> exitApplication();
            case "搜索用户" -> searchUsers();
            case "添加好友" -> {
                String input = JOptionPane.showInputDialog(this, "输入对方用户名：", "添加好友",
                        JOptionPane.PLAIN_MESSAGE);
                if (input != null && !input.isBlank()) {
                    addFriendByUsername(input.trim());
                }
            }
            case "待处理好友申请" -> showPendingRequestsMenu();
            case "刷新好友列表" -> state.client().send(MessageType.FRIEND_LIST_REQ, Map.of());
            case "创建群" -> createGroup();
            case "群管理" -> manageGroup();
            case "聊天记录查询" -> openHistoryFrame();
            case "文件传输记录" -> showFileRecords();
            case "修改昵称" -> changeNickname();
            case "使用说明" -> showUsage();
            case "关于" -> showAbout();
            default -> {
                // 其余菜单项（新建群/群管理等）不在这里出现，无需处理
            }
        }
    }

    /** ItemListener：下拉框切换在线状态后立即上报服务端 */
    @Override
    public void itemStateChanged(ItemEvent e) {
        if (e.getSource() != statusBox || e.getStateChange() != ItemEvent.SELECTED) {
            return;
        }
        String status = switch (String.valueOf(statusBox.getSelectedItem())) {
            case "忙碌" -> UserStatus.BUSY;
            case "隐身" -> UserStatus.INVISIBLE;
            case "离线" -> UserStatus.OFFLINE;
            default -> UserStatus.ONLINE;
        };
        state.setStatus(status);
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("status", status);
        state.client().send(MessageType.STATUS_REQ, fields);
        serverLabel.setText("状态已切换为：" + UserStatus.labelOf(status));
    }

    // ------------------------------------------------------------------ FriendListPanel 回调

    @Override
    public void openDirectChat(String peer) {
        openConversation(ConversationTarget.ofUser(peer, displayNameOf(peer)));
    }

    @Override
    public void openGroupChat(long groupId) {
        common.ChatGroup group = state.group(groupId);
        openConversation(ConversationTarget.ofGroup(groupId, group == null ? ("群 " + groupId) : group.name()));
    }

    @Override
    public void createGroup() {
        manageGroup();
        if (groupFrame != null) {
            groupFrame.focusCreateSection();
        }
    }

    @Override
    public void manageGroup() {
        if (groupFrame == null) {
            groupFrame = new GroupFrame(state);
        }
        state.client().send(MessageType.GROUP_LIST_REQ, Map.of());
        groupFrame.setVisible(true);
        groupFrame.toFront();
    }

    @Override
    public void searchUsers() {
        if (searchDialog == null) {
            searchDialog = new SearchUserDialog(this, state);
        }
        searchDialog.setVisible(true);
    }

    @Override
    public void addFriendByUsername(String username) {
        String message = JOptionPane.showInputDialog(this, "给对方留言（可留空）：", "好友申请",
                JOptionPane.PLAIN_MESSAGE);
        if (message == null) {
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("to", username);
        fields.put("message", message);
        state.client().send(MessageType.FRIEND_ADD_REQ, fields);
    }

    @Override
    public void deleteFriend(String peer) {
        state.client().send(MessageType.FRIEND_DELETE_REQ, Map.of("friend", peer));
    }

    // ------------------------------------------------------------------ 会话管理

    private void askAndOpenConversation() {
        List<Friend> friends = state.friendList();
        if (friends.isEmpty()) {
            JOptionPane.showMessageDialog(this, "还没有好友，先去「好友 - 搜索用户」加一个吧", "提示",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String[] options = new String[friends.size()];
        for (int i = 0; i < friends.size(); i++) {
            options[i] = friends.get(i).displayName() + " (" + friends.get(i).friendUsername() + ")";
        }
        String chosen = (String) JOptionPane.showInputDialog(this, "选择要聊天的好友：", "新建会话",
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        if (chosen != null) {
            openDirectChat(FriendListPanel.usernameOfLabel(chosen));
        }
    }

    private void openCurrentInFloatWindow() {
        ChatPanel panel = currentPanel();
        if (panel == null) {
            JOptionPane.showMessageDialog(this, "请先打开一个会话", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        new ChatFrame(state, panel.target()).setVisible(true);
    }

    /** 打开（或切换到）某个会话标签页 */
    private void openConversation(ConversationTarget target) {
        String key = state.keyOf(target);
        ChatPanel panel = panels.get(key);
        if (panel == null) {
            panel = new ChatPanel(state, target);
            panels.put(key, panel);
            conversationTabs.addTab(target.title(), panel);
            final ChatPanel created = panel;
            panel.loadLatestPage();
            SwingUtilities.invokeLater(() -> conversationTabs.setSelectedComponent(created));
        } else {
            conversationTabs.setSelectedComponent(panel);
        }
        if (!target.isGroup()) {
            // 打开会话即回执已读，对方能看到「已读」
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("peer", target.peer());
            state.client().send(MessageType.READ_ACK_REQ, fields);
        }
        state.clearUnread(key);
        refreshTabTitles();
        friendPanel.refreshFriends();
    }

    private ChatPanel currentPanel() {
        return (ChatPanel) conversationTabs.getSelectedComponent();
    }

    private ChatPanel panelOf(String key) {
        return panels.get(key);
    }

    /** 标签标题上带未读标记，切换会话时清除 */
    private void refreshTabTitles() {
        for (int i = 0; i < conversationTabs.getTabCount(); i++) {
            java.awt.Component component = conversationTabs.getComponentAt(i);
            if (component instanceof ChatPanel panel) {
                String title = panel.target().title();
                conversationTabs.setTitleAt(i, state.isUnread(panel.key()) ? "● " + title : title);
            }
        }
        friendPanel.refreshFriends();
    }

    private String displayNameOf(String peer) {
        Friend friend = state.friend(peer);
        return friend == null ? peer : friend.displayName();
    }

    // ------------------------------------------------------------------ 网络帧路由

    @Override
    public void onFrame(Frame frame) {
        // 这里在读线程上：先做纯数据解析，再统一切回 EDT 更新界面
        switch (frame.messageType()) {
            case FRIEND_LIST_RESP -> handleFriendList(frame.fields());
            case FRIEND_REQUEST_PUSH -> handleFriendRequestPush(frame.fields());
            case FRIEND_ADD_RESP, FRIEND_DELETE_RESP -> showInfoLater(frame.fields());
            case FRIEND_HANDLE_RESP -> handleFriendHandleResp(frame.fields());
            case FRIEND_LIST_CHANGED_PUSH -> onEdt(() -> state.client().send(MessageType.FRIEND_LIST_REQ, Map.of()));
            case STATUS_PUSH -> handleStatusPush(frame.fields());
            case CHAT_RECV_PUSH -> handleIncoming(frame.fields(), false);
            case OFFLINE_PUSH -> handleIncoming(frame.fields(), true);
            case CHAT_SEND_RESP -> handleSendReceipt(frame.fields());
            case READ_ACK_PUSH -> handleReadAck(frame.fields());
            case GROUP_LIST_RESP -> handleGroupList(frame.fields());
            case GROUP_LIST_CHANGED_PUSH -> onEdt(() -> {
                state.client().send(MessageType.GROUP_LIST_REQ, Map.of());
                if (groupFrame != null && groupFrame.isVisible()) {
                    groupFrame.reloadGroups();
                }
            });
            case GROUP_CREATE_RESP -> handleGroupCreateResp(frame.fields());
            case GROUP_MSG_PUSH -> handleGroupMessage(frame.fields());
            case GROUP_MSG_RESP -> handleSendReceipt(frame.fields());
            case GROUP_ANNOUNCE_PUSH -> handleAnnouncement(frame.fields());
            case FILE_SEND_PUSH -> handleFilePush(frame.fields());
            case FILE_SEND_RESP -> handleFileResponse(frame.fields());
            case HISTORY_RESP -> forwardToHistory(frame);
            case HEARTBEAT_ACK -> onEdt(() -> serverLabel.setText(
                    "服务端时间 " + Codec.get(frame.fields(), "serverTime", "") + "，在线 "
                            + Codec.get(frame.fields(), "online", "?") + " 人"));
            case KICK_OUT_PUSH -> handleKickOut(frame.fields());
            case ERROR_RESP -> showInfoLater(frame.fields());
            default -> {
                // 群管理窗、历史查询窗、用户搜索框各自注册为 ChatClient 监听器自行处理其应答帧，
                // 主窗口不重复转发，避免同一条应答被处理两次（例如成员表格插入重复行）
            }
        }
    }

    private void handleFriendList(Map<String, String> fields) {
        if (Codec.getBool(fields, "begin", false)) {
            onEdt(state::clearFriends);
        } else if (Codec.getBool(fields, "end", false)) {
            onEdt(() -> {
                friendPanel.refresh();
                refreshTabTitles();
                serverLabel.setText("好友列表已更新（" + state.friendList().size() + " 位好友）");
            });
        } else {
            Friend friend = Friend.fromFields(fields);
            onEdt(() -> state.putFriend(friend));
        }
    }

    private void handleGroupList(Map<String, String> fields) {
        if (Codec.getBool(fields, "begin", false)) {
            onEdt(state::clearGroups);
        } else if (Codec.getBool(fields, "end", false)) {
            onEdt(() -> {
                friendPanel.refresh();
                if (groupFrame != null) {
                    groupFrame.refreshGroups();
                }
            });
        } else {
            common.ChatGroup group = common.ChatGroup.fromFields(fields);
            onEdt(() -> state.putGroup(group));
        }
    }

    private void handleStatusPush(Map<String, String> fields) {
        String username = Codec.get(fields, "username", "");
        String status = Codec.get(fields, "status", UserStatus.OFFLINE);
        if (username.equals(state.username())) {
            onEdt(() -> {
                state.setStatus(status);
                serverLabel.setText("我的状态：" + UserStatus.labelOf(status));
            });
            return;
        }
        onEdt(() -> {
            state.updateFriendStatus(username, status);
            friendPanel.refreshFriends();
            ChatPanel panel = panelOf(state.keyOfUser(username));
            if (panel != null) {
                panel.updatePeerStatus(status);
            }
        });
    }

    private void handleIncoming(Map<String, String> fields, boolean offline) {
        Message message = Message.fromFields(fields);
        String peer = message.fromUser();
        onEdt(() -> {
            String key = state.keyOfUser(peer);
            state.appendHistory(key, message);
            ChatPanel panel = panelOf(key);
            boolean createdNow = panel == null;
            if (panel == null) {
                // 对方主动发来的第一条消息：自动帮他开一个标签页，但不要抢走当前焦点
                ConversationTarget target = ConversationTarget.ofUser(peer, displayNameOf(peer));
                panel = new ChatPanel(state, target);
                panels.put(key, panel);
                conversationTabs.addTab(target.title(), panel);
            }
            panel.onIncomingMessage(message);
            if (offline) {
                panel.appendSystem("（离线消息补发）来自 " + peer + "：" + message.content());
            }
            if (conversationTabs.getSelectedComponent() != panel || createdNow) {
                state.markUnread(key);
            }
            refreshTabTitles();
        });
    }

    private void handleSendReceipt(Map<String, String> fields) {
        String to = Codec.get(fields, "to", "");
        String peer = Codec.get(fields, "peer", "");
        long groupId = Codec.getLong(fields, "groupId", 0);
        String message = Codec.get(fields, "message", "");
        onEdt(() -> {
            ChatPanel panel = groupId > 0 ? panelOf(state.keyOfGroup(groupId))
                    : panelOf(state.keyOfUser(to));
            if (panel == null && peer != null && !peer.isEmpty()) {
                panel = panelOf(state.keyOfUser(peer));
            }
            if (panel != null) {
                panel.setReceipt("回执 " + TimeUtil.timeOf(TimeUtil.now()) + "：" + message);
            }
            serverLabel.setText(message);
        });
    }

    private void handleReadAck(Map<String, String> fields) {
        String peer = Codec.get(fields, "peer", "");
        String count = Codec.get(fields, "count", "0");
        onEdt(() -> {
            ChatPanel panel = panelOf(state.keyOfUser(peer));
            if (panel != null) {
                panel.appendSystem(peer + " 已读你的消息（" + count + " 条）");
            }
        });
    }

    private void handleGroupMessage(Map<String, String> fields) {
        Message message = Message.fromFields(fields);
        onEdt(() -> {
            long groupId = message.groupId();
            String key = state.keyOfGroup(groupId);
            state.appendHistory(key, message);
            ChatPanel panel = panelOf(key);
            if (panel == null) {
                common.ChatGroup group = state.group(groupId);
                ConversationTarget target = ConversationTarget.ofGroup(groupId,
                        group == null ? ("群 " + groupId) : group.name());
                panel = new ChatPanel(state, target);
                panels.put(key, panel);
                conversationTabs.addTab(target.title(), panel);
                state.markUnread(key);
            }
            panel.onIncomingMessage(message);
            if (conversationTabs.getSelectedComponent() != panel) {
                state.markUnread(key);
            }
            refreshTabTitles();
        });
    }

    private void handleAnnouncement(Map<String, String> fields) {
        long groupId = Codec.getLong(fields, "groupId", 0);
        String announcement = Codec.get(fields, "announcement", "");
        String message = Codec.get(fields, "message", "");
        boolean ok = Codec.getBool(fields, "ok", false);
        onEdt(() -> {
            ChatPanel panel = panelOf(state.keyOfGroup(groupId));
            if (panel != null && !announcement.isEmpty()) {
                panel.appendSystem("群公告更新：" + announcement);
            }
            if (ok) {
                JOptionPane.showMessageDialog(this, "群公告已发布：\n" + announcement, "群公告",
                        JOptionPane.INFORMATION_MESSAGE);
            } else if (message != null && !message.isEmpty()) {
                JOptionPane.showMessageDialog(this, message, "群公告", JOptionPane.WARNING_MESSAGE);
            }
            if (groupFrame != null) {
                groupFrame.refreshGroups();
            }
        });
    }

    private void handleFilePush(Map<String, String> fields) {
        String from = Codec.get(fields, "from", "");
        String fileName = Codec.get(fields, "fileName", "");
        String data = Codec.get(fields, "data", "");
        long size = Codec.getLong(fields, "fileSize", 0);
        String savedPath = FileNames.saveBase64("received_files", fileName, data);
        onEdt(() -> {
            receivedFiles.add(TimeUtil.now() + "  来自 " + from + "  " + fileName
                    + "  " + FileNames.readableSize(size) + "  → " + savedPath);
            ChatPanel panel = panelOf(state.keyOfUser(from));
            if (panel == null) {
                ConversationTarget target = ConversationTarget.ofUser(from, displayNameOf(from));
                panel = new ChatPanel(state, target);
                panels.put(state.keyOfUser(from), panel);
                conversationTabs.addTab(target.title(), panel);
            }
            state.appendHistory(state.keyOfUser(from), new Message(0, from, state.username(), 0,
                    "[文件] " + fileName, Message.TYPE_FILE, true, false, TimeUtil.now()));
            panel.appendSystem("收到来自 " + from + " 的文件 " + fileName + "（"
                    + FileNames.readableSize(size) + "）");
            JOptionPane.showMessageDialog(this,
                    "收到文件：" + fileName + "\n已保存到：\n" + savedPath
                            + (FileNames.isImage(fileName) ? "\n（这是一张图片）" : ""),
                    "文件接收完成", JOptionPane.INFORMATION_MESSAGE);
            refreshTabTitles();
        });
    }

    private void handleFileResponse(Map<String, String> fields) {
        boolean ok = Codec.getBool(fields, "ok", false);
        String fileName = Codec.get(fields, "fileName", "");
        String message = Codec.get(fields, "message", "");
        String path = Codec.get(fields, "serverPath", "");
        if (ok) {
            sentFiles.add(TimeUtil.now() + "  " + fileName + "  → 服务端 " + path);
        }
        onEdt(() -> {
            String to = Codec.get(fields, "to", "");
            ChatPanel panel = panelOf(state.keyOfUser(to));
            if (panel != null) {
                panel.appendSystem(ok ? "文件 " + fileName + " 发送成功：" + message
                        : "文件发送失败：" + message);
            }
            JOptionPane.showMessageDialog(this, message, ok ? "发送结果" : "发送失败",
                    ok ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
        });
    }

    private void handleFriendRequestPush(Map<String, String> fields) {
        // 两种用途共用一个类型：待处理申请（有 id）与处理结果通知（有 result）
        String result = Codec.get(fields, "result", "");
        if (!result.isEmpty()) {
            String message = Codec.get(fields, "message", "");
            onEdt(() -> {
                JOptionPane.showMessageDialog(this, message, "好友申请结果", JOptionPane.INFORMATION_MESSAGE);
                state.client().send(MessageType.FRIEND_LIST_REQ, Map.of());
            });
            return;
        }
        String fromName = Codec.get(fields, "fromName", Codec.get(fields, "fromUser", ""));
        String fromUser = Codec.get(fields, "fromUser", "");
        String text = Codec.get(fields, "message", "");
        long requestId = Codec.getLong(fields, "id", 0);
        pendingRequests++;
        onEdt(() -> {
            requestMenuItem.setText("待处理好友申请（" + pendingRequests + "）");
            int choice = JOptionPane.showConfirmDialog(this,
                    fromName + "（" + fromUser + "）请求加你为好友\n留言：" + text + "\n\n是否同意？",
                    "好友申请", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
            boolean accept = choice == JOptionPane.YES_OPTION;
            Map<String, String> response = new LinkedHashMap<>();
            response.put("requestId", String.valueOf(requestId));
            response.put("accept", Codec.bool(accept));
            state.client().send(MessageType.FRIEND_HANDLE_REQ, response);
            pendingRequests = Math.max(pendingRequests - 1, 0);
            requestMenuItem.setText(pendingRequests > 0
                    ? "待处理好友申请（" + pendingRequests + "）" : "待处理好友申请");
        });
    }

    private void handleFriendHandleResp(Map<String, String> fields) {
        String requestId = Codec.get(fields, "requestId", "");
        String message = Codec.get(fields, "message", "");
        if (!requestId.isEmpty()) {
            onEdt(() -> {
                JOptionPane.showMessageDialog(this, message, "好友申请", JOptionPane.INFORMATION_MESSAGE);
                state.client().send(MessageType.FRIEND_LIST_REQ, Map.of());
            });
        } else {
            onEdt(() -> {
                JOptionPane.showMessageDialog(this, message, "好友申请结果",
                        JOptionPane.INFORMATION_MESSAGE);
                state.client().send(MessageType.FRIEND_LIST_REQ, Map.of());
            });
        }
    }

    private void handleKickOut(Map<String, String> fields) {
        String reason = Codec.get(fields, "reason", "账号在其他地方登录");
        onEdt(() -> {
            JOptionPane.showMessageDialog(this, reason, "已被踢下线", JOptionPane.WARNING_MESSAGE);
            connectionLabel.setText("连接已断开");
            connectionLabel.setForeground(UITheme.OFFLINE);
            conversationTabs.setEnabled(false);
            friendPanel.setEnabled(false);
        });
    }

    private void showInfoLater(Map<String, String> fields) {
        String message = Codec.get(fields, "message", Codec.get(fields, "error", ""));
        if (message.isEmpty()) {
            return;
        }
        onEdt(() -> JOptionPane.showMessageDialog(this, message, "提示", JOptionPane.INFORMATION_MESSAGE));
    }

    /** 历史查询应答的分帧重组：source=chat 的由会话面板消费，source=history 的交给历史查询窗 */
    private void forwardToHistory(Frame frame) {
        Map<String, String> fields = frame.fields();
        if ("history".equals(Codec.get(fields, "source", "chat"))) {
            // 历史查询窗自己注册了监听器，这里不重复处理
            return;
        }
        onEdt(() -> {
            if (Codec.getBool(fields, "begin", false)) {
                historyBuffer.clear();
                long groupId = Codec.getLong(fields, "groupId", 0);
                String peer = Codec.get(fields, "peer", "");
                pendingHistoryKey = groupId > 0 ? state.keyOfGroup(groupId) : state.keyOfUser(peer);
            } else if (Codec.getBool(fields, "end", false)) {
                ChatPanel panel = pendingHistoryKey == null ? null : panelOf(pendingHistoryKey);
                if (panel != null) {
                    panel.onHistoryResponse(new ArrayList<>(historyBuffer),
                            Codec.getInt(fields, "page", 1), Codec.getInt(fields, "pages", 1),
                            Codec.getBool(fields, "prepend", false));
                }
                historyBuffer.clear();
                pendingHistoryKey = null;
            } else {
                historyBuffer.add(Message.fromFields(fields));
            }
        });
    }

    private void handleGroupCreateResp(Map<String, String> fields) {
        String message = Codec.get(fields, "message", "");
        boolean ok = Codec.getBool(fields, "ok", false);
        onEdt(() -> {
            if (!message.isEmpty()) {
                serverLabel.setText(message);
            }
            if (ok) {
                state.client().send(MessageType.GROUP_LIST_REQ, Map.of());
            }
        });
    }

    private final List<Message> historyBuffer = new ArrayList<>();
    private String pendingHistoryKey;

    // ------------------------------------------------------------------ 其他功能

    private void showPendingRequestsMenu() {
        JOptionPane.showMessageDialog(this,
                pendingRequests > 0 ? "有 " + pendingRequests + " 条待处理的好友申请，已弹出询问框" :
                        "暂无待处理的好友申请。别人加你时会自动弹窗询问。",
                "好友申请", JOptionPane.INFORMATION_MESSAGE);
    }

    private void openHistoryFrame() {
        if (historyFrame == null) {
            historyFrame = new HistoryFrame(state);
        }
        historyFrame.setVisible(true);
        historyFrame.toFront();
        historyFrame.preselectCurrentPanel(panels.get(currentKeyOrNull()));
    }

    private String currentKeyOrNull() {
        ChatPanel panel = currentPanel();
        return panel == null ? null : panel.key();
    }

    private void showFileRecords() {
        String[] columns = {"时间 / 说明", "文件", "去向", "落盘 / 备注"};
        DefaultTableModel model = new DefaultTableModel(columns, 0);
        for (String record : sentFiles) {
            model.addRow(new Object[]{"发送", record, "服务端", ""});
        }
        for (String record : receivedFiles) {
            model.addRow(new Object[]{"接收", record, "本机", ""});
        }
        JTable table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        JScrollPane scrollPane = new JScrollPane(table);
        scrollPane.setPreferredSize(new java.awt.Dimension(720, 300));
        JOptionPane.showMessageDialog(this, scrollPane,
                "文件传输记录（本机 %d 条）".formatted(sentFiles.size() + receivedFiles.size()),
                JOptionPane.PLAIN_MESSAGE);
    }

    private void changeNickname() {
        String nickname = JOptionPane.showInputDialog(this, "新的昵称：", state.nickname());
        if (nickname == null || nickname.isBlank()) {
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("nickname", nickname.trim());
        fields.put("avatar", state.avatar());
        state.client().send(MessageType.USER_UPDATE_REQ, fields);
        state.updateProfile(nickname.trim(), state.avatar());
        userLabel.setText("当前用户：" + state.nickname() + "（" + state.username() + "）");
        setTitle("即时通讯系统 - " + state.nickname());
        JOptionPane.showMessageDialog(this, "昵称已更新为 " + nickname, "修改成功",
                JOptionPane.INFORMATION_MESSAGE);
    }

    private void showUsage() {
        JOptionPane.showMessageDialog(this, """
                使用说明
                1. 左侧「好友」列表单击即可打开会话，群列表单击打开群聊；
                2. 底部下拉框可切换在线 / 忙碌 / 隐身 / 离线状态；
                3. 会话内「发送文件」可传图片与文件，接收方自动保存到 received_files 目录；
                4. 「记录 - 聊天记录查询」支持按会话、时间范围与关键字检索并分页；
                5. 「群组 - 群管理」可建群、邀请成员、移除成员与发布公告（仅群主可移除）。
                """, "使用说明", JOptionPane.INFORMATION_MESSAGE);
    }

    private void showAbout() {
        JOptionPane.showMessageDialog(this, """
                即时通讯系统  1.0
                客户端：Java 21 + Swing + 自研定长头文本协议
                服务端：Socket 线程池 + ConcurrentHashMap 在线会话表
                数据库：MySQL 8（不可用时自动切换内存兜底模式）
                当前用户：%s    连接：%s
                """.formatted(state.username(), state.client().endpoint()),
                "关于", JOptionPane.INFORMATION_MESSAGE);
    }

    private void logout() {
        state.client().send(MessageType.LOGOUT_REQ, Map.of());
        state.client().close();
        dispose();
        SwingUtilities.invokeLater(() -> new LoginFrame().setVisible(true));
    }

    private void exitApplication() {
        int choice = JOptionPane.showConfirmDialog(this, "确定退出即时通讯系统吗？", "退出",
                JOptionPane.OK_CANCEL_OPTION);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }
        state.client().send(MessageType.LOGOUT_REQ, Map.of());
        state.client().close();
        dispose();
        System.exit(0);
    }

    @Override
    public void onDisconnected(String reason) {
        onEdt(() -> {
            connectionLabel.setText("连接已断开：" + reason);
            connectionLabel.setForeground(UITheme.OFFLINE);
            serverLabel.setText("请重新登录以恢复连接");
        });
    }

    /** 在 EDT 上执行；已经处于 EDT 时直接执行，避免消息顺序被推迟 */
    private static void onEdt(Runnable action) {
        if (SwingUtilities.isEventDispatchThread()) {
            action.run();
        } else {
            SwingUtilities.invokeLater(action);
        }
    }

    /** 注销监听（退出登录、窗口重开时调用，避免同一个客户端堆叠多个主窗口监听） */
    public void detach() {
        state.client().removeListener(this);
    }

    /** 便于自测与调试：当前打开的会话数 */
    public int openConversationCount() {
        return panels.size();
    }

    /** 便于调试：把当前会话列表拼成一行文本 */
    public String describeConversations() {
        List<String> titles = new ArrayList<>();
        for (ChatPanel panel : panels.values()) {
            titles.add(panel.target().title() + (state.isUnread(panel.key()) ? "(未读)" : ""));
        }
        return titles.toString();
    }
}
