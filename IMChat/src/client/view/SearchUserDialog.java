package client.view;

import client.model.ClientState;
import client.net.ClientListener;
import common.Codec;
import common.Frame;
import common.MessageType;
import common.UserStatus;

import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户搜索对话框：按用户名/昵称模糊查找，并可直接发送好友申请。
 * <p>
 * <b>课程知识点落点</b>：{@code JList}（搜索结果列表）+ {@code JScrollPane}、
 * {@code JTextField}（关键字，回车即搜索）、{@code ActionListener}/{@code getSource()}、
 * {@code JOptionPane}（申请结果提示）。
 * <p>
 * <b>为什么用「分帧列表」协议？</b>
 * 服务端把搜索结果拆成「begin 帧 → N 个条目帧 → end 帧」发送（见
 * {@code RequestDispatcher#sendList}）。本对话框收到 begin 就清空列表、
 * 收到条目就追加、收到 end 才提示结果。这样即使结果很多也不会撑爆单帧，
 * 而且用户能看到列表「逐条出现」的过程。
 */
public final class SearchUserDialog extends JDialog implements ClientListener, ActionListener {

    private final ClientState state;
    private final JTextField keywordField = new JTextField(16);
    private final JButton searchButton = new JButton("搜索");
    private final JButton addButton = new JButton("发送好友申请");
    private final JButton closeButton = new JButton("关闭");
    private final DefaultListModel<String> resultModel = new DefaultListModel<>();
    private final JList<String> resultList = new JList<>(resultModel);
    private final JLabel infoLabel = new JLabel("输入用户名或昵称关键字后回车搜索");
    private final List<String> resultUsernames = new ArrayList<>();

    public SearchUserDialog(JFrame owner, ClientState state) {
        super(owner, "搜索用户", true);
        this.state = state;
        buildUI();
        state.client().addListener(this);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                state.client().removeListener(SearchUserDialog.this);
            }
        });
        setSize(460, 420);
        setLocationRelativeTo(owner);
    }

    private void buildUI() {
        JPanel top = new JPanel(new BorderLayout(6, 6));
        JPanel searchRow = new JPanel(new BorderLayout(6, 0));
        searchRow.add(keywordField, BorderLayout.CENTER);
        searchRow.add(searchButton, BorderLayout.EAST);
        top.add(searchRow, BorderLayout.CENTER);
        infoLabel.setForeground(UITheme.SYSTEM_TEXT);
        top.add(infoLabel, BorderLayout.SOUTH);
        top.setBorder(UITheme.padding(10, 12, 6, 12));

        resultList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane scroll = new JScrollPane(resultList);
        scroll.setBorder(UITheme.titledBorder("搜索结果（双击查看资料）"));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        buttons.add(closeButton);
        buttons.add(addButton);

        add(top, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);

        searchButton.addActionListener(this);
        addButton.addActionListener(this);
        closeButton.addActionListener(this);
        keywordField.addActionListener(this);
        resultList.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) {
                    showSelectedProfile();
                }
            }
        });
        UITheme.applyFont(getContentPane());
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        Object source = e.getSource();
        if (source == searchButton || source == keywordField) {
            String keyword = keywordField.getText().trim();
            infoLabel.setText("正在搜索：" + (keyword.isEmpty() ? "（全部用户）" : keyword));
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("keyword", keyword);
            state.client().send(MessageType.USER_SEARCH_REQ, fields);
        } else if (source == addButton) {
            sendFriendRequest();
        } else if (source == closeButton) {
            state.client().removeListener(this);
            dispose();
        }
    }

    private void showSelectedProfile() {
        int index = resultList.getSelectedIndex();
        if (index < 0 || index >= resultUsernames.size()) {
            return;
        }
        JOptionPane.showMessageDialog(this, "用户：" + resultUsernames.get(index)
                + "\n" + resultList.getSelectedValue(), "用户资料", JOptionPane.INFORMATION_MESSAGE);
    }

    private void sendFriendRequest() {
        int index = resultList.getSelectedIndex();
        if (index < 0 || index >= resultUsernames.size()) {
            JOptionPane.showMessageDialog(this, "请先在列表中选择一个用户", "提示",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        String target = resultUsernames.get(index);
        String message = JOptionPane.showInputDialog(this, "给对方留言（可留空）：", "好友申请",
                JOptionPane.PLAIN_MESSAGE);
        if (message == null) {
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("to", target);
        fields.put("message", message);
        state.client().send(MessageType.FRIEND_ADD_REQ, fields);
        infoLabel.setText("已向 " + target + " 发送好友申请");
    }

    @Override
    public void onFrame(Frame frame) {
        if (frame.messageType() != MessageType.USER_SEARCH_RESP) {
            return;
        }
        Map<String, String> fields = frame.fields();
        if (Codec.getBool(fields, "begin", false)) {
            SwingUtilities.invokeLater(() -> {
                resultModel.clear();
                resultUsernames.clear();
            });
            return;
        }
        if (Codec.getBool(fields, "end", false)) {
            int count = resultModel.size();
            SwingUtilities.invokeLater(() ->
                    infoLabel.setText("共找到 " + count + " 位用户，选中后点「发送好友申请」"));
            return;
        }
        String username = Codec.get(fields, "username", "");
        String nickname = Codec.get(fields, "nickname", username);
        boolean isFriend = Codec.getBool(fields, "isFriend", false);
        boolean online = Codec.getBool(fields, "online", false);
        String line = (online ? "● " : "○ ") + nickname + " (" + username + ")"
                + (isFriend ? "  [已是好友]" : "") + "  状态：" + UserStatus.labelOf(
                Codec.get(fields, "status", UserStatus.OFFLINE));
        SwingUtilities.invokeLater(() -> {
            resultModel.addElement(line);
            resultUsernames.add(username);
        });
    }
}
