package common;

import java.util.HashMap;
import java.util.Map;

/**
 * 消息类型枚举：协议头第 5 个字节的取值集合。
 * <p>
 * 用枚举而不是裸 int 常量，好处有三点：
 * <ol>
 *   <li>类型码与业务语义绑定在一处，服务端 switch 分发时不会写错数字；</li>
 *   <li>客户端能拿到可读名字，日志里直接打印 {@code LOGIN_REQ} 而不是 {@code 1}；</li>
 *   <li>收到未知类型时能统一映射为 {@link #UNKNOWN}，而不是让断言式的 switch 抛异常，
 *       这对「对端版本不一致」这种现实情况更友好——未知类型回一条 ERROR_RESP 即可，连接不必断。</li>
 * </ol>
 * <p>
 * 命名约定：{@code _REQ} 客户端发起、{@code _RESP} 服务端应答、{@code _PUSH} 服务端主动推送。
 */
public enum MessageType {

    UNKNOWN(0, "未知类型"),

    // ---------------- 账号 ----------------
    LOGIN_REQ(1, "登录请求"),
    LOGIN_RESP(2, "登录应答"),
    REGISTER_REQ(3, "注册请求"),
    REGISTER_RESP(4, "注册应答"),
    LOGOUT_REQ(5, "登出请求"),
    USER_UPDATE_REQ(6, "修改昵称或头像"),
    USER_UPDATE_RESP(7, "修改资料应答"),
    STATUS_REQ(8, "切换在线状态"),
    STATUS_PUSH(9, "好友状态推送"),

    // ---------------- 连接保活 ----------------
    HEARTBEAT(10, "心跳"),
    HEARTBEAT_ACK(11, "心跳应答"),
    KICK_OUT_PUSH(12, "被踢下线通知"),
    ERROR_RESP(13, "通用错误应答"),

    // ---------------- 好友 ----------------
    FRIEND_LIST_REQ(20, "好友列表请求"),
    FRIEND_LIST_RESP(21, "好友列表应答"),
    USER_SEARCH_REQ(22, "搜索用户请求"),
    USER_SEARCH_RESP(23, "搜索用户应答"),
    FRIEND_ADD_REQ(24, "发送好友申请"),
    FRIEND_ADD_RESP(25, "好友申请应答"),
    FRIEND_REQUEST_PUSH(26, "收到好友申请推送"),
    FRIEND_HANDLE_REQ(27, "同意或拒绝好友申请"),
    FRIEND_HANDLE_RESP(28, "处理好友申请应答"),
    FRIEND_DELETE_REQ(29, "删除好友请求"),
    FRIEND_DELETE_RESP(30, "删除好友应答"),
    FRIEND_LIST_CHANGED_PUSH(31, "好友列表变更通知"),
    FRIEND_GROUP_REQ(32, "修改好友分组"),
    FRIEND_GROUP_RESP(33, "修改好友分组应答"),

    // ---------------- 单聊 ----------------
    CHAT_SEND_REQ(40, "发送单聊消息"),
    CHAT_SEND_RESP(41, "发送结果回执"),
    CHAT_RECV_PUSH(42, "收到单聊消息推送"),
    OFFLINE_PUSH(43, "离线消息补发"),
    READ_ACK_REQ(44, "消息已读回执"),
    READ_ACK_PUSH(45, "对端已读通知"),

    // ---------------- 群聊 ----------------
    GROUP_CREATE_REQ(50, "创建群请求"),
    GROUP_CREATE_RESP(51, "创建群应答"),
    GROUP_LIST_REQ(52, "群列表请求"),
    GROUP_LIST_RESP(53, "群列表应答"),
    GROUP_MEMBER_REQ(54, "群成员请求"),
    GROUP_MEMBER_RESP(55, "群成员应答"),
    GROUP_INVITE_REQ(56, "邀请入群"),
    GROUP_INVITE_RESP(57, "邀请入群应答"),
    GROUP_REMOVE_REQ(58, "移出群成员"),
    GROUP_REMOVE_RESP(59, "移出群成员应答"),
    GROUP_ANNOUNCE_REQ(60, "发布群公告"),
    GROUP_ANNOUNCE_PUSH(61, "群公告推送"),
    GROUP_MSG_REQ(62, "发送群消息"),
    GROUP_MSG_RESP(63, "群消息回执"),
    GROUP_MSG_PUSH(64, "群消息推送"),
    GROUP_LIST_CHANGED_PUSH(65, "群列表变更通知"),

    // ---------------- 文件与记录 ----------------
    FILE_SEND_REQ(70, "发送文件"),
    FILE_SEND_PUSH(71, "收到文件推送"),
    FILE_SEND_RESP(72, "文件发送回执"),
    HISTORY_REQ(80, "历史记录查询请求"),
    HISTORY_RESP(81, "历史记录查询应答");

    private static final Map<Integer, MessageType> BY_CODE = new HashMap<>();

    static {
        for (MessageType type : values()) {
            BY_CODE.put(type.code, type);
        }
    }

    private final int code;
    private final String label;

    MessageType(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public int code() {
        return code;
    }

    public String label() {
        return label;
    }

    /**
     * 类型码 → 枚举。
     * <p>
     * 非法或未知类型返回 {@link #UNKNOWN} 而不是抛异常：网络对端可能是旧版本，
     * 服务端应该能优雅地回一条错误应答，而不是因为一个陌生数字就把整条连接打断。
     */
    public static MessageType fromCode(int code) {
        MessageType type = BY_CODE.get(code);
        return type == null ? UNKNOWN : type;
    }

    public static boolean isKnown(int code) {
        return BY_CODE.containsKey(code);
    }
}
