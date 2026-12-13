package client.view;

import client.model.ClientState;
import client.net.ClientListener;
import common.ChatGroup;
import common.Codec;
import common.Frame;
import common.GroupMember;
import common.MessageType;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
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

/**
 * 群管理窗口：建群、邀请/移除成员、发布群公告。
 * <p>
 * <b>课程知识点落点</b>：{@code JTabbedPane}（把「建群 / 成员管理 / 群公告」三块功能分页组织）、
 * {@code JTable} + {@code JScrollPane}（成员表格，只读，带表头）、
 * {@code JComboBox} + {@code ItemListener}（切换群 → 自动加载成员，体现「事件联动」）、
 * {@code JTextField}/{@code JTextArea}（群名、成员列表、公告正文）、
 * {@code ActionListener}/{@code getSource()}、{@code JOptionPane}（操作结果提示）。
 * <p>
 * <b>权限为什么要在这里「也」判断一次？</b>
 * 界面上会按角色灰掉「移除成员」按钮，但那只是体验优化——
 * 真正的授权判断在服务端（{@code GROUP_REMOVE_REQ} 处理器里校验群主身份）。
 * 客户端禁用按钮不能替代服务端校验，否则抓包伪造一个请求就能越权。
 */
public final class GroupFrame extends JFrame implements ClientListener, ActionListener, ItemListener {

    private final ClientState state;

    private final JComboBox<String> groupBox = new JComboBox<>();
    private final JTextField newGroupName = new JTextField(14);
    private final JTextField newGroupMembers = new JTextField(20);
    private final JTextArea newGroupAnnouncement = new JTextArea(3, 24);
    private final JButton createButton = new JButton("创建群");
    private final JTable memberTable = new JTable();
    private final DefaultTableModel memberModel = new DefaultTableModel(
            new String[]{"用户名", "昵称", "角色", "在线"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTextField inviteUser = new JTextField(12);
    private final JButton inviteButton = new JButton("邀请入群");
    private final JButton removeButton = new JButton("移除选中成员");
    private final JButton refreshButton = new JButton("刷新成员");
    private final JTextArea announcementArea = new JTextArea(6, 30);
    private final JButton announceButton = new JButton("发布群公告");
    private final JLabel infoLabel = new JLabel("请选择或创建一个群");

    private List<ChatGroup> groupCache = new ArrayList<>();
    /** 抑制「程序设置下拉框选中项」时触发的 ItemEvent，避免无限请求 */
    private boolean fillingGroups;

    public GroupFrame(ClientState state) {
        super("群管理 - 即时通讯系统");
        this.state = state;
        buildUI();
        state.client().addListener(this);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                state.client().removeListener(GroupFrame.this);
                dispose();
            }
        });
        setSize(620, 520);
        setLocationRelativeTo(null);
        reloadGroups();
    }

    private void buildUI() {
        JTabbedPane tabs = new JTabbedPane();

        // 选项卡 1：创建群
        JPanel createPanel = new JPanel(new GridLayout(0, 2, 8, 10));
        createPanel.setBorder(UITheme.padding(16, 16, 16, 16));
        createPanel.add(new JLabel("群名称："));
        createPanel.add(newGroupName);
        createPanel.add(new JLabel("邀请成员（用户名逗号分隔）："));
        createPanel.add(newGroupMembers);
        createPanel.add(new JLabel("群公告："));
        createPanel.add(new JScrollPane(newGroupAnnouncement));
        JPanel createButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        createButtons.add(createButton);
        createPanel.add(new JLabel(" "));
        createPanel.add(createButtons);
        tabs.addTab("创建群", createPanel);

        // 选项卡 2：成员管理
        JPanel memberPanel = new JPanel(new BorderLayout(6, 6));
        memberPanel.setBorder(UITheme.padding(12, 12, 12, 12));
        JPanel chooseRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        chooseRow.add(new JLabel("选择群："));
        chooseRow.add(groupBox);
        chooseRow.add(refreshButton);
        memberPanel.add(chooseRow, BorderLayout.NORTH);

        memberTable.setModel(memberModel);
        memberTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        memberTable.getTableHeader().setReorderingAllowed(false);
        memberPanel.add(new JScrollPane(memberTable), BorderLayout.CENTER);

        JPanel memberActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        memberActions.add(new JLabel("邀请："));
        memberActions.add(inviteUser);
        memberActions.add(inviteButton);
        memberActions.add(removeButton);
        memberPanel.add(memberActions, BorderLayout.SOUTH);
        tabs.addTab("成员管理", memberPanel);

        // 选项卡 3：群公告
        JPanel announcePanel = new JPanel(new BorderLayout(6, 6));
        announcePanel.setBorder(UITheme.padding(12, 12, 12, 12));
        announcePanel.add(new JLabel("群公告内容（发布后推送给全部成员，仅群主可发布）："), BorderLayout.NORTH);
        announcePanel.add(new JScrollPane(announcementArea), BorderLayout.CENTER);
        JPanel announceButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        announceButtons.add(announceButton);
        announcePanel.add(announceButtons, BorderLayout.SOUTH);
        tabs.addTab("群公告", announcePanel);

        add(tabs, BorderLayout.CENTER);
        infoLabel.setBorder(UITheme.padding(6, 12, 8, 12));
        infoLabel.setForeground(UITheme.SYSTEM_TEXT);
        add(infoLabel, BorderLayout.SOUTH);

        createButton.addActionListener(this);
        inviteButton.addActionListener(this);
        removeButton.addActionListener(this);
        refreshButton.addActionListener(this);
        announceButton.addActionListener(this);
        inviteUser.addActionListener(this);
        groupBox.addItemListener(this);
        UITheme.applyFont(getContentPane());
    }

    /** 建群后把焦点放到「创建群」页，方便直接输入 */
    public void focusCreateSection() {
        newGroupName.requestFocusInWindow();
    }

    // ------------------------------------------------------------------ 请求

    /** 请求群列表（主窗口收到群变更推送时也会调用） */
    public void reloadGroups() {
        state.client().send(MessageType.GROUP_LIST_REQ, Map.of("owner", state.username()));
    }

    public void refreshGroups() {
        List<ChatGroup> groups = state.groupList();
        groupCache = groups;
        fillingGroups = true;
        try {
            String current = String.valueOf(groupBox.getSelectedItem());
            groupBox.removeAllItems();
            for (ChatGroup group : groups) {
                groupBox.addItem(group.id() + "# " + group.name() + "（" + group.memberCount() + " 人）");
            }
            if (current != null && groupBox.getItemCount() > 0) {
                for (int i = 0; i < groupBox.getItemCount(); i++) {
                    if (groupBox.getItemAt(i).equals(current)) {
                        groupBox.setSelectedIndex(i);
                        break;
                    }
                }
            }
        } finally {
            fillingGroups = false;
        }
        if (groupBox.getItemCount() > 0) {
            requestMembers(selectedGroupId());
        } else {
            memberModel.setRowCount(0);
            infoLabel.setText("你还没有加入任何群，可以在「创建群」页新建一个");
        }
    }

    private long selectedGroupId() {
        String item = String.valueOf(groupBox.getSelectedItem());
        int hash = item.indexOf('#');
        if (hash <= 0) {
            return 0;
        }
        try {
            return Long.parseLong(item.substring(0, hash).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void requestMembers(long groupId) {
        if (groupId <= 0) {
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("groupId", String.valueOf(groupId));
        state.client().send(MessageType.GROUP_MEMBER_REQ, fields);
    }

    // ------------------------------------------------------------------ 事件

    @Override
    public void actionPerformed(ActionEvent e) {
        Object source = e.getSource();
        if (source == createButton) {
            createGroup();
        } else if (source == inviteButton || source == inviteUser) {
            inviteMember();
        } else if (source == removeButton) {
            removeMember();
        } else if (source == refreshButton) {
            requestMembers(selectedGroupId());
        } else if (source == announceButton) {
            publishAnnouncement();
        }
    }

    /** ItemListener：切换群下拉框后自动加载该群成员（事件联动的典型用法） */
    @Override
    public void itemStateChanged(ItemEvent e) {
        if (e.getSource() == groupBox && e.getStateChange() == ItemEvent.SELECTED && !fillingGroups) {
            long groupId = selectedGroupId();
            requestMembers(groupId);
            ChatGroup group = state.group(groupId);
            if (group != null) {
                announcementArea.setText(group.announcement());
                infoLabel.setText("当前群：" + group.name() + "，群主：" + group.ownerName());
            }
        }
    }

    private void createGroup() {
        String name = newGroupName.getText().trim();
        if (name.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请填写群名称", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("name", name);
        fields.put("members", newGroupMembers.getText().trim());
        fields.put("announcement", newGroupAnnouncement.getText().trim());
        state.client().send(MessageType.GROUP_CREATE_REQ, fields);
        infoLabel.setText("已提交建群请求：" + name);
    }

    private void inviteMember() {
        long groupId = selectedGroupId();
        String user = inviteUser.getText().trim();
        if (groupId <= 0 || user.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请选择群并填写要邀请的用户名", "提示",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("groupId", String.valueOf(groupId));
        fields.put("user", user);
        state.client().send(MessageType.GROUP_INVITE_REQ, fields);
    }

    private void removeMember() {
        long groupId = selectedGroupId();
        int row = memberTable.getSelectedRow();
        if (groupId <= 0 || row < 0) {
            JOptionPane.showMessageDialog(this, "请先在成员表格中选择要移除的成员", "提示",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        String username = String.valueOf(memberModel.getValueAt(row, 0));
        int choice = JOptionPane.showConfirmDialog(this, "确定把 " + username + " 移出本群吗？",
                "移除成员", JOptionPane.OK_CANCEL_OPTION);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("groupId", String.valueOf(groupId));
        fields.put("user", username);
        state.client().send(MessageType.GROUP_REMOVE_REQ, fields);
    }

    private void publishAnnouncement() {
        long groupId = selectedGroupId();
        if (groupId <= 0) {
            JOptionPane.showMessageDialog(this, "请先选择群", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("groupId", String.valueOf(groupId));
        fields.put("announcement", announcementArea.getText().trim());
        state.client().send(MessageType.GROUP_ANNOUNCE_REQ, fields);
    }

    // ------------------------------------------------------------------ 网络回调

    @Override
    public void onFrame(Frame frame) {
        Map<String, String> fields = frame.fields();
        switch (frame.messageType()) {
            case GROUP_MEMBER_RESP -> {
                if (Codec.getBool(fields, "begin", false)) {
                    onEdt(() -> memberModel.setRowCount(0));
                    return;
                }
                if (Codec.getBool(fields, "end", false)) {
                    long groupId = Codec.getLong(fields, "groupId", 0);
                    String groupName = Codec.get(fields, "groupName", "");
                    String announcement = Codec.get(fields, "announcement", "");
                    int rows = memberModel.getRowCount();
                    onEdt(() -> {
                        infoLabel.setText("群「" + groupName + "」共 " + rows + " 位成员");
                        if (!announcement.isEmpty()) {
                            announcementArea.setText(announcement);
                        }
                        if (groupId > 0) {
                            ChatGroup group = state.group(groupId);
                            if (group != null) {
                                state.putGroup(new ChatGroup(group.id(), group.name(), group.ownerId(),
                                        group.ownerName(), announcement, group.createdAt(), rows));
                            }
                        }
                    });
                    return;
                }
                GroupMember member = GroupMember.fromFields(fields);
                onEdt(() -> memberModel.addRow(new Object[]{
                        member.username(), member.displayName(),
                        member.isOwner() ? "群主" : "成员",
                        Codec.getBool(fields, "online", false) ? "在线" : "离线"}));
            }
            case GROUP_CREATE_RESP -> {
                boolean ok = Codec.getBool(fields, "ok", false);
                String message = Codec.get(fields, "message", "");
                onEdt(() -> {
                    infoLabel.setText(message);
                    JOptionPane.showMessageDialog(this, message, ok ? "建群成功" : "建群失败",
                            ok ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
                    if (ok) {
                        newGroupName.setText("");
                        newGroupMembers.setText("");
                        newGroupAnnouncement.setText("");
                        reloadGroups();
                    }
                });
            }
            case GROUP_INVITE_RESP, GROUP_REMOVE_RESP -> {
                String message = Codec.get(fields, "message", "");
                boolean ok = Codec.getBool(fields, "ok", false);
                onEdt(() -> {
                    infoLabel.setText(message);
                    JOptionPane.showMessageDialog(this, message, "群成员操作",
                            ok ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.WARNING_MESSAGE);
                    if (ok) {
                        requestMembers(selectedGroupId());
                        reloadGroups();
                    }
                });
            }
            case GROUP_ANNOUNCE_PUSH -> {
                String message = Codec.get(fields, "message", "");
                boolean ok = Codec.getBool(fields, "ok", false);
                String announcement = Codec.get(fields, "announcement", "");
                onEdt(() -> {
                    if (!ok && !message.isEmpty()) {
                        JOptionPane.showMessageDialog(this, message, "群公告", JOptionPane.WARNING_MESSAGE);
                    } else if (ok) {
                        infoLabel.setText("公告已发布");
                    }
                    if (!announcement.isEmpty()) {
                        announcementArea.setText(announcement);
                    }
                });
            }
            default -> {
                // 其它帧与本窗口无关
            }
        }
    }

    private static void onEdt(Runnable action) {
        if (SwingUtilities.isEventDispatchThread()) {
            action.run();
        } else {
            SwingUtilities.invokeLater(action);
        }
    }
}
