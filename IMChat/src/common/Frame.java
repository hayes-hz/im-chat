package common;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一个完整协议帧：类型码 + 正文。
 * <p>
 * 用 record 而不是普通类，是因为帧是纯粹的<b>不可变值对象</b>——
 * 拆包完成后它的类型与正文不会再变，用 record 一次声明就自动获得构造器、访问器、
 * equals/hashCode/toString，也就没有多余的可变状态可以被误改。
 * <p>
 * 正文的统一编码是「{@code key=value} 用 {@code &} 连接」的扁平文本（见 {@link Codec}），
 * 所以帧对外提供 {@link #fields()} 直接拿到解析后的 Map，业务代码不必再关心字符串。
 */
public record Frame(int type, byte[] body) {

    /** 空正文帧：心跳、登出这类无参数消息用它 */
    public static Frame of(int type) {
        return new Frame(type, new byte[0]);
    }

    /** 用字符串正文构造（内部转 UTF-8） */
    public static Frame of(int type, String body) {
        return new Frame(type, (body == null ? "" : body).getBytes(StandardCharsets.UTF_8));
    }

    /** 用键值对构造，自动走 {@link Codec#encode} */
    public static Frame of(int type, Map<String, String> fields) {
        return new Frame(type, Codec.encode(fields).getBytes(StandardCharsets.UTF_8));
    }

    public static Frame of(MessageType type, Map<String, String> fields) {
        return of(type.code(), fields);
    }

    public static Frame of(MessageType type, String body) {
        return of(type.code(), body);
    }

    /** 正文按 UTF-8 解成字符串；二进制正文（文件分块）不应调用它 */
    public String text() {
        return new String(body, StandardCharsets.UTF_8);
    }

    /** 解析成键值表；空正文返回空 Map 而不是 null，省掉调用方的判空 */
    public Map<String, String> fields() {
        return Codec.decode(text());
    }

    public int bodyLength() {
        return body.length;
    }

    public MessageType messageType() {
        return MessageType.fromCode(type);
    }

    /** 编成可整块写入 Socket 的字节数组 */
    public byte[] toBytes() {
        return Protocol.encode(type, body);
    }

    /** 便于日志与自测展示；正文过长时截断，避免刷屏 */
    public String summary() {
        String content = text();
        if (content.length() > 120) {
            content = content.substring(0, 120) + "...";
        }
        return messageType() + "(" + type + ")[" + body.length + "]" + content;
    }

    /** 便捷构造可变键值表（业务侧常用） */
    public static Map<String, String> newFields() {
        return new LinkedHashMap<>();
    }
}
