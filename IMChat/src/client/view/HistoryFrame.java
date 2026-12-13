package client.view;

import client.model.ClientState;
import client.net.ClientListener;
import common.ChatGroup;
import common.Codec;
import common.Frame;
import common.Friend;
import common.Message;
import common.MessageType;
import common.Pager;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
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
 * 聊天记录查询窗口：按「会话 + 时间范围 + 关键字」检索并分页浏览。
 * <p>
 * <b>课程知识点落点</b>：{@code JTable} + {@code JScrollPane}（结果表格，支持点表头排序）、
 * {@code JComboBox} + {@code ItemListener}（切换「私聊 / 群聊」时联动启用对应的选择控件，
 * 以及切换每页条数）、{@code JTextField}/{@code JLabel}/{@code JButton}（条件与翻页）、
 * {@code ActionListener}/{@code getSource()}（查询、上一页、下一页、导出）。
 * <p>
 * <b>为什么把「每页条数」做成下拉框而不是输入框？</b>
 * 分页大小是有限枚举（10/20/50/100），下拉框能防止用户输入 0 或负数导致
 * 服务端算出非法 OFFSET；这也正好演示了 {@code ItemListener} 的用途。
 * <p>
 * <b>分页信息从哪来？</b>
 * 服务端在 HISTORY_RESP 的首帧里带回 {@code page/pageSize/total/pages}，
 * 界面据此显示「第 2/4 页，共 37 条」并决定翻页按钮是否可点。
 */
public final class HistoryFrame extends JFrame implements ClientListener, ActionListener, ItemListener {

    private final ClientState state;

    private final JComboBox<String> scopeBox = new JComboBox<>(new String[]{"私聊记录", "群聊记录"});
    private final JComboBox<String> peerBox = new JComboBox<>();
    private final JComboBox<String> groupBox = new JComboBox<>();
    private final JTextField keywordField = new JTextField(10);
    private final JTextField fromField = new JTextField("2026-09-01", 10);
    private final JTextField toField = new JTextField("2026-12-31", 10);
    private final JComboBox<String> pageSizeBox = new JComboBox<>(new String[]{"10", "20", "50", "100"});
    private final JButton queryButton = new JButton("查询");
    private final JButton prevButton = new JButton("上一页");
    private final JButton nextButton = new JButton("下一页");
    private final JButton exportButton = new JButton("导出为文本");
    private final JLabel pageLabel = new JLabel("尚未查询");
    private final DefaultTableModel tableModel = new DefaultTableModel(
            new String[]{"时间", "会话", "发送者", "接收者", "类型", "内容"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable table = new JTable(tableModel);

    private final List<Message> pageBuffer = new ArrayList<>();
    private final List<Message> lastResult = new ArrayList<>();
    private int currentPage = 1;
    private int totalPages = 0;
    private int totalRows = 0;

    public HistoryFrame(ClientState state) {
        super("聊天记录查询 - 即时通讯系统");
        this.state = state;
        buildUI();
        state.client().addListener(this);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                state.client().removeListener(HistoryFrame.this);
                dispose();
            }
        });
        setSize(900, 560);
        setLocationRelativeTo(null);
        refreshChoices();
    }

    private void buildUI() {
        JPanel filter = new JPanel(new GridLayout(3, 6, 8, 6));
        filter.setBorder(UITheme.titledBorder("查询条件"));
        filter.add(new JLabel("记录范围："));
        filter.add(scopeBox);
        filter.add(new JLabel("联系人："));
        filter.add(peerBox);
        filter.add(new JLabel("关键字："));
        filter.add(keywordField);
        filter.add(new JLabel("起始时间："));
        filter.add(fromField);
        filter.add(new JLabel("结束时间："));
        filter.add(toField);
        filter.add(new JLabel("每页条数："));
        filter.add(pageSizeBox);
        filter.add(new JLabel("群组："));
        filter.add(groupBox);
        filter.add(new JLabel("时间格式 2026-09-01 或 2026-09-01 09:00:00"));
        filter.add(new JLabel(" "));
        JPanel queryButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        queryButtons.add(queryButton);
        filter.add(new JLabel(" "));
        filter.add(queryButtons);

        table.setModel(tableModel);
        table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        table.getColumnModel().getColumn(5).setPreferredWidth(360);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setBorder(UITheme.titledBorder("查询结果"));

        JPanel pager = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        pager.add(prevButton);
        pager.add(nextButton);
        pager.add(pageLabel);
        pager.add(exportButton);

        add(filter, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        add(pager, BorderLayout.SOUTH);

        queryButton.addActionListener(this);
        prevButton.addActionListener(this);
        nextButton.addActionListener(this);
        exportButton.addActionListener(this);
        keywordField.addActionListener(this);
        scopeBox.addItemListener(this);
        pageSizeBox.addItemListener(this);
        UITheme.applyFont(getContentPane());
        updateScopeControls();
        pageSizeBox.setSelectedItem("20");
    }

    /** 供主窗口调用：从当前会话面板带入默认联系人 */
    public void preselectCurrentPanel(ChatPanel panel) {
        refreshChoices();
        if (panel == null) {
            return;
        }
        if (panel.target().isGroup()) {
            scopeBox.setSelectedItem("群聊记录");
            for (int i = 0; i < groupBox.getItemCount(); i++) {
                if (groupBox.getItemAt(i).startsWith(panel.target().groupId() + "#")) {
                    groupBox.setSelectedIndex(i);
                    break;
                }
            }
        } else {
            scopeBox.setSelectedItem("私聊记录");
            for (int i = 0; i < peerBox.getItemCount(); i++) {
                if (peerBox.getItemAt(i).equals(panel.target().peer())) {
                    peerBox.setSelectedIndex(i);
                    break;
                }
            }
        }
    }

    private void refreshChoices() {
        String peer = (String) peerBox.getSelectedItem();
        peerBox.removeAllItems();
        for (Friend friend : state.friendList()) {
            peerBox.addItem(friend.friendUsername());
        }
        if (peer != null) {
            for (int i = 0; i < peerBox.getItemCount(); i++) {
                if (peerBox.getItemAt(i).equals(peer)) {
                    peerBox.setSelectedIndex(i);
                    break;
                }
            }
        }
        String group = (String) groupBox.getSelectedItem();
        groupBox.removeAllItems();
        for (ChatGroup chatGroup : state.groupList()) {
            groupBox.addItem(chatGroup.id() + "# " + chatGroup.name());
        }
        if (group != null) {
            for (int i = 0; i < groupBox.getItemCount(); i++) {
                if (groupBox.getItemAt(i).equals(group)) {
                    groupBox.setSelectedIndex(i);
                    break;
                }
            }
        }
    }

    // ------------------------------------------------------------------ 事件

    @Override
    public void actionPerformed(ActionEvent e) {
        Object source = e.getSource();
        if (source == queryButton || source == keywordField) {
            currentPage = 1;
            query(currentPage);
        } else if (source == prevButton) {
            if (currentPage > 1) {
                query(currentPage - 1);
            } else {
                JOptionPane.showMessageDialog(this, "已经是第一页", "提示", JOptionPane.INFORMATION_MESSAGE);
            }
        } else if (source == nextButton) {
            if (currentPage < totalPages) {
                query(currentPage + 1);
            } else {
                JOptionPane.showMessageDialog(this, "已经是最后一页", "提示", JOptionPane.INFORMATION_MESSAGE);
            }
        } else if (source == exportButton) {
            exportAsText();
        }
    }

    /** ItemListener：范围切换与每页条数变化时的联动 */
    @Override
    public void itemStateChanged(ItemEvent e) {
        if (e.getSource() == scopeBox) {
            updateScopeControls();
        } else if (e.getSource() == pageSizeBox && e.getStateChange() == ItemEvent.SELECTED) {
            pageLabel.setText("每页 " + pageSizeBox.getSelectedItem() + " 条，点「查询」生效");
        }
    }

    private void updateScopeControls() {
        boolean group = "群聊记录".equals(scopeBox.getSelectedItem());
        peerBox.setEnabled(!group);
        groupBox.setEnabled(group);
        keywordField.setToolTipText("关键字会匹配消息正文，留空表示不限");
    }

    private int pageSize() {
        try {
            return Integer.parseInt(String.valueOf(pageSizeBox.getSelectedItem()));
        } catch (NumberFormatException e) {
            return Pager.DEFAULT_PAGE_SIZE;
        }
    }

    private void query(int page) {
        if (!state.client().isConnected()) {
            JOptionPane.showMessageDialog(this, "尚未连接服务端", "查询失败", JOptionPane.ERROR_MESSAGE);
            return;
        }
        boolean group = "群聊记录".equals(scopeBox.getSelectedItem());
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("source", "history");
        fields.put("page", String.valueOf(Math.max(page, 1)));
        fields.put("pageSize", String.valueOf(pageSize()));
        fields.put("keyword", keywordField.getText().trim());
        fields.put("from", fromField.getText().trim());
        fields.put("to", toField.getText().trim());
        if (group) {
            fields.put("groupId", String.valueOf(selectedGroupId()));
        } else {
            fields.put("peer", String.valueOf(peerBox.getSelectedItem()));
        }
        state.client().send(MessageType.HISTORY_REQ, fields);
        pageLabel.setText("查询中…");
    }

    private long selectedGroupId() {
        String item = (String) groupBox.getSelectedItem();
        if (item == null) {
            return 0;
        }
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

    private void exportAsText() {
        if (lastResult.isEmpty()) {
            JOptionPane.showMessageDialog(this, "还没有可导出的查询结果", "提示",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        StringBuilder builder = new StringBuilder("聊天记录导出（" + lastResult.size() + " 条）\n");
        for (Message message : lastResult) {
            builder.append(message.createdAt()).append("  ")
                    .append(message.fromUser()).append(" → ")
                    .append(message.isGroupMessage() ? ("群" + message.groupId()) : message.toUser())
                    .append("  [").append(message.msgType()).append("]  ")
                    .append(message.content()).append('\n');
        }
        // 导出到剪贴板：不写文件也就没有路径/权限问题，粘贴到报告里正合适
        java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new java.awt.datatransfer.StringSelection(builder.toString()), null);
        JOptionPane.showMessageDialog(this, "已把 " + lastResult.size()
                + " 条记录复制到剪贴板（可直接粘贴到文档中）", "导出完成",
                JOptionPane.INFORMATION_MESSAGE);
    }

    // ------------------------------------------------------------------ 网络回调

    @Override
    public void onFrame(Frame frame) {
        if (frame.messageType() != MessageType.HISTORY_RESP) {
            return;
        }
        Map<String, String> fields = frame.fields();
        if (!"history".equals(Codec.get(fields, "source", "chat"))) {
            return;
        }
        if (Codec.getBool(fields, "begin", false)) {
            SwingUtilities.invokeLater(() -> {
                pageBuffer.clear();
                updateScopeControls();
            });
            return;
        }
        if (Codec.getBool(fields, "end", false)) {
            int page = Codec.getInt(fields, "page", 1);
            int pages = Codec.getInt(fields, "pages", 0);
            int total = Codec.getInt(fields, "total", 0);
            long groupId = Codec.getLong(fields, "groupId", 0);
            String peer = Codec.get(fields, "peer", "");
            List<Message> snapshot = new ArrayList<>(pageBuffer);
            SwingUtilities.invokeLater(() -> renderPage(snapshot, page, pages, total, groupId, peer));
            return;
        }
        pageBuffer.add(Message.fromFields(fields));
    }

    private void renderPage(List<Message> messages, int page, int pages, int total,
                            long groupId, String peer) {
        currentPage = page;
        totalPages = pages;
        totalRows = total;
        lastResult.clear();
        lastResult.addAll(messages);
        tableModel.setRowCount(0);
        for (Message message : messages) {
            String conversation = message.isGroupMessage() ? ("群 " + message.groupId()) : peer;
            tableModel.addRow(new Object[]{
                    message.createdAt(),
                    conversation,
                    message.fromUser(),
                    message.isGroupMessage() ? "（群聊）" : message.toUser(),
                    message.msgType(),
                    message.content()});
        }
        pageLabel.setText("第 " + Math.max(page, 1) + "/" + Math.max(pages, 1)
                + " 页　本页 " + messages.size() + " 条　共 " + total + " 条");
        prevButton.setEnabled(page > 1);
        nextButton.setEnabled(pages > 0 && page < pages);
        if (messages.isEmpty()) {
            pageLabel.setText(pageLabel.getText() + "　（没有符合条件的记录）");
        }
    }
}
