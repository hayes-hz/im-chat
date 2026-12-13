package client.view;

import client.model.ClientState;
import client.model.ConversationTarget;
import client.net.ClientListener;
import common.Codec;
import common.Frame;
import common.Message;
import common.MessageType;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * 独立会话窗口：把一个 {@link ChatPanel} 单独放进一个新的 {@code JFrame}。
 * <p>
 * <b>为什么还要独立窗口，标签页不够用吗？</b>
 * 标签页适合「同时盯几个会话」，但边聊边看别的窗口时标签页会被主窗口挡住。
 * 独立窗口可以拉出来摆在屏幕任意位置（多显示器场景尤其有用），
 * 这也是主流 IM 都保留的交互。
 * <p>
 * <b>实现要点</b>：本窗口复用同一个 {@link ChatPanel} 与同一份 {@link ClientState}，
 * 所以主窗口标签页与它看到的是同一份数据，不会出现「两个窗口消息不同步」。
 * 它自己注册为 {@code ClientListener}，只处理与<b>本会话</b>相关的帧
 * （用 {@code peer}/{@code groupId} 判断归属），其余帧一律忽略。
 */
public final class ChatFrame extends JFrame implements ClientListener {

    private final ClientState state;
    private final ConversationTarget target;
    private final ChatPanel panel;
    /** 本窗口是否正在等待历史应答（区分自己发的请求与别处的请求） */
    private boolean awaitingHistory;

    public ChatFrame(ClientState state, ConversationTarget target) {
        super(target.title() + " - 会话窗口");
        this.state = state;
        this.target = target;
        this.panel = new ChatPanel(state, target);

        setLayout(new BorderLayout());
        add(panel, BorderLayout.CENTER);
        UITheme.applyFont(getContentPane());

        state.client().addListener(this);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                state.client().removeListener(ChatFrame.this);
                dispose();
            }
        });

        setSize(560, 520);
        setLocationByPlatform(true);
        openHistory();
    }

    private void openHistory() {
        if (!state.history(state.keyOf(target)).isEmpty()) {
            panel.renderAll();
            return;
        }
        awaitingHistory = true;
        panel.loadLatestPage();
    }

    @Override
    public void onFrame(Frame frame) {
        MessageType type = frame.messageType();
        java.util.Map<String, String> fields = frame.fields();

        switch (type) {
            case CHAT_RECV_PUSH, OFFLINE_PUSH -> {
                Message message = Message.fromFields(fields);
                if (!target.isGroup() && message.fromUser().equals(target.peer())) {
                    onEdt(() -> {
                        state.appendHistory(state.keyOf(target), message);
                        panel.onIncomingMessage(message);
                    });
                }
            }
            case GROUP_MSG_PUSH -> {
                Message message = Message.fromFields(fields);
                if (target.isGroup() && message.groupId() == target.groupId()) {
                    onEdt(() -> {
                        state.appendHistory(state.keyOf(target), message);
                        panel.onIncomingMessage(message);
                    });
                }
            }
            case CHAT_SEND_RESP, GROUP_MSG_RESP -> {
                boolean groupReply = Codec.getLong(fields, "groupId", 0) > 0;
                if (groupReply == target.isGroup()) {
                    String message = Codec.get(fields, "message", "");
                    onEdt(() -> panel.setReceipt("回执：" + message));
                }
            }
            case READ_ACK_PUSH -> {
                String peer = Codec.get(fields, "peer", "");
                if (!target.isGroup() && peer.equals(target.peer())) {
                    onEdt(() -> panel.appendSystem(peer + " 已读你的消息"));
                }
            }
            case STATUS_PUSH -> {
                String username = Codec.get(fields, "username", "");
                if (!target.isGroup() && username.equals(target.peer())) {
                    String status = Codec.get(fields, "status", "");
                    onEdt(() -> panel.updatePeerStatus(status));
                }
            }
            case HISTORY_RESP -> {
                if (!awaitingHistory) {
                    return;
                }
                java.util.Map<String, String> begin = fields;
                if (Codec.getBool(begin, "begin", false)) {
                    buffer.clear();
                    return;
                }
                if (Codec.getBool(begin, "end", false)) {
                    awaitingHistory = false;
                    long groupId = Codec.getLong(begin, "groupId", 0);
                    String peer = Codec.get(begin, "peer", "");
                    boolean mine = target.isGroup() ? groupId == target.groupId() : peer.equals(target.peer());
                    if (mine) {
                        List<Message> snapshot = new ArrayList<>(buffer);
                        int page = Codec.getInt(begin, "page", 1);
                        int pages = Codec.getInt(begin, "pages", 1);
                        onEdt(() -> panel.onHistoryResponse(snapshot, page, pages, false));
                    }
                    buffer.clear();
                    return;
                }
                buffer.add(Message.fromFields(begin));
            }
            default -> {
                // 与本会话无关的帧（群管理、搜索等）由主窗口处理
            }
        }
    }

    private final List<Message> buffer = new ArrayList<>();

    private static void onEdt(Runnable action) {
        if (SwingUtilities.isEventDispatchThread()) {
            action.run();
        } else {
            SwingUtilities.invokeLater(action);
        }
    }
}
