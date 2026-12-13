package client.view;

import client.model.ClientState;
import common.Friend;
import common.UserStatus;

import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.event.ListSelectionEvent;
import javax.swing.event.ListSelectionListener;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.util.List;

/**
 * 好友与群列表面板（主窗口左栏）。
 * <p>
 * <b>课程知识点落点</b>：{@code JList}（好友列表与群列表，选中即切换会话）、
 * {@code JComboBox} + {@code ItemListener}（按分组筛选好友）、
 * {@code JSplitPane}（上下分区可拖动）、{@code ListSelectionListener}（列表选择事件）、
 * {@code ActionListener}/{@code getSource()}（各个按钮）。
 * <p>
 * <b>MVC 体现</b>：本类只做「展示 + 把用户操作转成回调」，
 * 数据全从 {@link ClientState} 读、动作全部交给 {@link Callback} 的实现（MainFrame）。
 * 它不碰网络、不碰数据库，因此可以独立测试「列表刷新是否正确」。
 * <p>
 * <b>为什么列表用 {@code DefaultListModel} 而不是数组重建？</b>
 * {@code DefaultListModel} 支持增量更新（clear + add 或 removeElement），
 * 组件会自动重绘；若每次 {@code setListData(new String[]{...})}，
 * 用户当前的选中项会被重置，体验上表现为「一刷新好友列表，正在聊的会话就跳走了」。
 */
public final class FriendListPanel extends JPanel implements ActionListener, ItemListener {

    /** 与主窗口的交互回调：把「用户想做什么」交给控制器处理 */
    public interface Callback {
        void openDirectChat(String peer);

        void openGroupChat(long groupId);

        void createGroup();

        void manageGroup();

        void searchUsers();

        void addFriendByUsername(String username);

        void deleteFriend(String peer);
    }

    private final ClientState state;
    private final Callback callback;

    private final DefaultListModel<String> friendModel = new DefaultListModel<>();
    private final DefaultListModel<String> groupModel = new DefaultListModel<>();
    private final JList<String> friendList = new JList<>(friendModel);
    private final JList<String> groupList = new JList<>(groupModel);
    private final JComboBox<String> groupFilter = new JComboBox<>(new String[]{"全部"});
    private final JTextField searchField = new JTextField(10);
    private final JButton searchButton = new JButton("搜索");
    private final JButton addButton = new JButton("加好友");
    private final JButton deleteButton = new JButton("删好友");
    private final JButton createGroupButton = new JButton("建群");
    private final JButton manageGroupButton = new JButton("群管理");
    private final JLabel summaryLabel = new JLabel("好友 0 人 / 群 0 个");
    private final JLabel onlineLabel = new JLabel(" ");

    /** 刷新列表时抑制选择事件，避免「列表被重填」被误当成「用户点了某个好友」 */
    private boolean refreshing;

    public FriendListPanel(ClientState state, Callback callback) {
        this.state = state;
        this.callback = callback;
        buildUI();
        refresh();
    }

    private void buildUI() {
        setLayout(new BorderLayout());

        JPanel searchPanel = new JPanel(new BorderLayout(6, 0));
        searchPanel.add(searchField, BorderLayout.CENTER);
        searchPanel.add(searchButton, BorderLayout.EAST);
        searchPanel.setBorder(UITheme.padding(8, 8, 4, 8));

        JPanel filterPanel = new JPanel(new BorderLayout(6, 0));
        filterPanel.add(new JLabel("分组："), BorderLayout.WEST);
        filterPanel.add(groupFilter, BorderLayout.CENTER);
        filterPanel.setBorder(UITheme.padding(0, 8, 6, 8));

        JPanel north = new JPanel(new BorderLayout());
        north.add(searchPanel, BorderLayout.NORTH);
        north.add(filterPanel, BorderLayout.SOUTH);

        friendList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        groupList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        friendList.setCellRenderer(new StatusListCellRenderer());
        friendList.setBorder(UITheme.padding(2, 4, 2, 4));

        JScrollPane friendScroll = new JScrollPane(friendList);
        friendScroll.setBorder(UITheme.titledBorder("好友"));
        JScrollPane groupScroll = new JScrollPane(groupList);
        groupScroll.setBorder(UITheme.titledBorder("我的群"));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, friendScroll, groupScroll);
        split.setResizeWeight(0.6);
        split.setBorder(null);

        JPanel buttons = new JPanel(new GridLayout(2, 3, 4, 4));
        buttons.setBorder(UITheme.padding(6, 8, 4, 8));
        buttons.add(searchButton);
        buttons.add(addButton);
        buttons.add(deleteButton);
        buttons.add(createGroupButton);
        buttons.add(manageGroupButton);
        buttons.add(new JLabel(" "));

        JPanel south = new JPanel(new BorderLayout());
        south.add(buttons, BorderLayout.CENTER);
        summaryLabel.setForeground(UITheme.SYSTEM_TEXT);
        onlineLabel.setForeground(UITheme.SYSTEM_TEXT);
        JPanel info = new JPanel(new GridLayout(2, 1));
        info.setBorder(UITheme.padding(0, 10, 8, 10));
        info.add(summaryLabel);
        info.add(onlineLabel);
        south.add(info, BorderLayout.SOUTH);

        add(north, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        add(south, BorderLayout.SOUTH);

        searchButton.addActionListener(this);
        addButton.addActionListener(this);
        deleteButton.addActionListener(this);
        createGroupButton.addActionListener(this);
        manageGroupButton.addActionListener(this);
        searchField.addActionListener(this);
        groupFilter.addItemListener(this);
        friendList.addListSelectionListener(new ListSelectionListener() {
            @Override
            public void valueChanged(ListSelectionEvent e) {
                if (refreshing || e.getValueIsAdjusting()) {
                    return;
                }
                String selected = friendList.getSelectedValue();
                if (selected != null) {
                    callback.openDirectChat(usernameOfLabel(selected));
                }
            }
        });
        groupList.addListSelectionListener(new ListSelectionListener() {
            @Override
            public void valueChanged(ListSelectionEvent e) {
                if (refreshing || e.getValueIsAdjusting()) {
                    return;
                }
                String selected = groupList.getSelectedValue();
                if (selected != null) {
                    callback.openGroupChat(groupIdOfLabel(selected));
                }
            }
        });
        UITheme.applyFont(this);
    }

    // ------------------------------------------------------------------ 事件

    @Override
    public void actionPerformed(ActionEvent e) {
        Object source = e.getSource();
        if (source == searchButton || source == searchField) {
            callback.searchUsers();
        } else if (source == addButton) {
            String input = JOptionPane.showInputDialog(this, "输入对方用户名（3~20 位字母数字下划线）：",
                    "添加好友", JOptionPane.PLAIN_MESSAGE);
            if (input != null && !input.isBlank()) {
                callback.addFriendByUsername(input.trim());
            }
        } else if (source == deleteButton) {
            String selected = friendList.getSelectedValue();
            if (selected == null) {
                JOptionPane.showMessageDialog(this, "请先在列表中选择一位好友", "提示",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
            String peer = usernameOfLabel(selected);
            int choice = JOptionPane.showConfirmDialog(this, "确定删除好友 " + peer + " 吗？此操作不可撤销。",
                    "删除好友", JOptionPane.OK_CANCEL_OPTION);
            if (choice == JOptionPane.OK_OPTION) {
                callback.deleteFriend(peer);
            }
        } else if (source == createGroupButton) {
            callback.createGroup();
        } else if (source == manageGroupButton) {
            callback.manageGroup();
        }
    }

    /** ItemListener：分组下拉框变化时重新筛选好友列表 */
    @Override
    public void itemStateChanged(ItemEvent e) {
        if (e.getSource() == groupFilter && e.getStateChange() == ItemEvent.SELECTED) {
            refreshFriends();
        }
    }

    // ------------------------------------------------------------------ 刷新

    /** 全量刷新：好友 + 分组下拉 + 群列表 */
    public void refresh() {
        refreshGroupFilter();
        refreshFriends();
        refreshGroups();
        updateSummary();
    }

    /** 只刷新好友列表（状态推送、好友变更时调用） */
    public void refreshFriends() {
        refreshing = true;
        try {
            String selected = friendList.getSelectedValue();
            String filter = String.valueOf(groupFilter.getSelectedItem());
            List<Friend> friends = state.friendListOf(filter);
            friendModel.clear();
            for (Friend friend : friends) {
                friendModel.addElement(label(friend));
            }
            // 尽量恢复原选中项，避免刷新后「正在聊的人从列表里消失」
            if (selected != null && friendModel.contains(selected)) {
                friendList.setSelectedValue(selected, true);
            }
        } finally {
            refreshing = false;
        }
        updateSummary();
    }

    private void refreshGroupFilter() {
        refreshing = true;
        try {
            String current = String.valueOf(groupFilter.getSelectedItem());
            List<String> groups = state.friendGroups();
            groupFilter.removeAllItems();
            groupFilter.addItem("全部");
            for (String group : groups) {
                groupFilter.addItem(group);
            }
            groupFilter.setSelectedItem(groups.contains(current) || "全部".equals(current) ? current : "全部");
        } finally {
            refreshing = false;
        }
    }

    private void refreshGroups() {
        refreshing = true;
        try {
            String selected = groupList.getSelectedValue();
            groupModel.clear();
            state.groupList().forEach(group ->
                    groupModel.addElement(group.id() + "# " + group.name()
                            + "（" + group.memberCount() + " 人）"));
            if (selected != null && groupModel.contains(selected)) {
                groupList.setSelectedValue(selected, true);
            }
        } finally {
            refreshing = false;
        }
    }

    private void updateSummary() {
        int friends = state.friendList().size();
        int online = 0;
        for (Friend friend : state.friendList()) {
            if (UserStatus.visibleAsOnline(friend.friendStatus())) {
                online++;
            }
        }
        summaryLabel.setText("好友 " + friends + " 人（在线 " + online + "）/ 群 " + state.groupList().size() + " 个");
        onlineLabel.setText("未读会话 " + state.unreadCount() + " 个　当前用户：" + state.nickname());
    }

    /** 列表项文本：用「●/○ + 昵称(用户名)」表达在线状态（列表本身是纯文本，只能靠字符区分） */
    private static String label(Friend friend) {
        String dot = friend.isOnline() ? "● " : "○ ";
        String group = "「" + friend.groupName() + "」";
        return dot + friend.displayName() + " (" + friend.friendUsername() + ") " + group;
    }

    /** 从列表项文本里还原用户名：括号里的内容就是用户名 */
    public static String usernameOfLabel(String label) {
        int open = label.indexOf('(');
        int close = label.indexOf(')', open + 1);
        if (open >= 0 && close > open) {
            return label.substring(open + 1, close);
        }
        return label;
    }

    /** 从「群号# 群名」文本里还原群号 */
    public static long groupIdOfLabel(String label) {
        int hash = label.indexOf('#');
        if (hash <= 0) {
            return 0;
        }
        try {
            return Long.parseLong(label.substring(0, hash).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 列表渲染器：把在线好友显示成绿色，离线用灰色，一眼可辨 */
    private static final class StatusListCellRenderer extends javax.swing.DefaultListCellRenderer {
        @Override
        public java.awt.Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                               boolean isSelected, boolean cellHasFocus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index,
                    isSelected, cellHasFocus);
            if (!isSelected) {
                label.setForeground(value != null && value.toString().startsWith("● ")
                        ? new Color(0x1F7A3D) : new Color(0x555B66));
            }
            return label;
        }
    }
}
