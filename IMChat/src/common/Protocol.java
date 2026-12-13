package common;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 自研「定长头 + 正文」应用层协议。
 * <p>
 * <b>为什么要自己定协议？</b>
 * TCP 是<b>面向字节流</b>的：它只保证字节按序到达，不保证「一次 send 对应一次 read」。
 * 因此一次 read 可能读到两条消息（粘包），也可能只读到半条（半包）。
 * 解决办法就是在应用层自己划出边界——本协议用 9 字节定长头声明正文长度，
 * 接收方先攒够 9 字节头，再按头里的长度攒够正文，一个完整帧才算到齐。
 * <p>
 * <b>头部布局（共 9 字节，大端序）</b>
 * <pre>
 *   偏移 0..3   4 字节魔数 "IMCH"    —— 用于快速识别流是否错位
 *   偏移 4      1 字节消息类型        —— 见 {@link MessageType}
 *   偏移 5..8   4 字节正文长度（int） —— UTF-8 正文的字节数，不含头部
 * </pre>
 * <b>为什么正文用 UTF-8 而不是 Java 的 writeUTF？</b>
 * {@code DataOutputStream.writeUTF} 的长度字段只有 2 字节，单个字符串上限 64KB，
 * 发一张图片的 Base64 就会溢出；而且它自带一套修改过的 UTF-8 变体，跨语言不通用。
 * 自己写 4 字节长度 + 标准 UTF-8 字节，既没有长度上限问题，也便于排查（抓包能看到明文）。
 * <p>
 * 本类只负责「按协议拼一个字节数组」与「校验头部字段」，
 * 拆包状态机在 {@link FrameDecoder} 里。
 */
public final class Protocol {

    /** 魔数，4 字节 ASCII。收到不合法的魔数说明流已错位，必须断开而不是继续猜 */
    public static final byte[] MAGIC = {'I', 'M', 'C', 'H'};

    /** 定长头长度：4 + 1 + 4 */
    public static final int HEADER_LENGTH = 9;

    /** 正文长度上限 8MB。超过它要么是头部被读错，要么是恶意包，一律拒绝，防止内存被撑爆 */
    public static final int MAX_BODY_LENGTH = 8 * 1024 * 1024;

    private Protocol() {
    }

    /**
     * 把「类型 + 字符串正文」编码成一个可整块写入 Socket 的字节数组。
     *
     * @param type 消息类型码，见 {@link MessageType}
     * @param body 正文，允许为空字符串（表示无参数的请求）
     */
    public static byte[] encode(int type, String body) {
        byte[] payload = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
        return encode(type, payload);
    }

    /**
     * 把「类型 + 二进制正文」编码成完整帧。文件分块走这条路径。
     *
     * @throws ProtocolException 正文超过 {@link #MAX_BODY_LENGTH} 时抛出
     */
    public static byte[] encode(int type, byte[] payload) {
        if (payload == null) {
            payload = new byte[0];
        }
        if (payload.length > MAX_BODY_LENGTH) {
            throw new ProtocolException("正文过长，无法编码：" + payload.length + " 字节");
        }
        byte[] out = new byte[HEADER_LENGTH + payload.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        out[4] = (byte) type;
        writeInt(out, 5, payload.length);
        System.arraycopy(payload, 0, out, HEADER_LENGTH, payload.length);
        return out;
    }

    /** 从头部偏移 5 处读 4 字节大端整数 */
    public static int readBodyLength(byte[] header, int offset) {
        return ((header[offset + 5] & 0xFF) << 24)
                | ((header[offset + 6] & 0xFF) << 16)
                | ((header[offset + 7] & 0xFF) << 8)
                | (header[offset + 8] & 0xFF);
    }

    /** 从头部偏移 4 处读 1 字节类型码（无符号） */
    public static int readType(byte[] header, int offset) {
        return header[offset + 4] & 0xFF;
    }

    /** 校验头部魔数是否匹配 */
    public static boolean hasValidMagic(byte[] header, int offset) {
        for (int i = 0; i < MAGIC.length; i++) {
            if (header[offset + i] != MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * 校验头部里的长度字段是否合法。
     * <p>
     * 长度字段是接收方分配缓冲区的依据，所以它必须被当成不可信输入：
     * 负数（被当成 int 读时高位为 1）和超过上限的值都说明数据流已经错位或者对端在恶意构造。
     */
    public static boolean isValidBodyLength(int length) {
        return length >= 0 && length <= MAX_BODY_LENGTH;
    }

    /** 一个还没读满的头部是否可以直接判定为「已错位」（魔数不对） */
    public static boolean isCorrupted(byte[] header, int offset) {
        return !hasValidMagic(header, offset);
    }

    private static void writeInt(byte[] target, int offset, int value) {
        target[offset] = (byte) (value >>> 24);
        target[offset + 1] = (byte) (value >>> 16);
        target[offset + 2] = (byte) (value >>> 8);
        target[offset + 3] = (byte) value;
    }

    /** 便于自测与排查：把头部渲染成可读文本 */
    public static String describeHeader(byte[] header, int offset) {
        return "magic=" + new String(header, offset, 4, StandardCharsets.US_ASCII)
                + ",type=" + readType(header, offset)
                + ",length=" + readBodyLength(header, offset);
    }

    /** 自测用：判断两段字节是否完全一致 */
    public static boolean sameBytes(byte[] a, byte[] b) {
        return Arrays.equals(a, b);
    }
}
