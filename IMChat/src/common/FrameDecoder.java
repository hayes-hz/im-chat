package common;

import java.util.ArrayList;
import java.util.List;

/**
 * 拆包状态机：把「随便切分的字节流」还原成「一个个完整帧」。
 * <p>
 * <b>这是整个网络层最容易被写错的地方。</b>
 * TCP 只保证字节有序，一次 {@code read} 可能返回：
 * <ul>
 *   <li><b>粘包</b>：两条消息连在一个字节数组里到达；</li>
 *   <li><b>半包</b>：一条消息被拆成两段，第一段先到；</li>
 *   <li><b>混合</b>：一次读到 1.6 条消息，剩下 0.4 条的头部还缺 3 个字节。</li>
 * </ul>
 * 所以绝不能用「一次 read 一个帧」的写法。这里用<b>累积缓冲区</b>实现：
 * 每次 {@link #feed(byte[])} 把新数据追加到缓冲区尾部，
 * 然后循环「只要缓冲区里还有 ≥9 字节的头，就读出正文长度，长度够了就完整取出一个帧并从缓冲区移除」，
 * 长度不够就原样留在缓冲区等下次数据。
 * <p>
 * <b>缓冲区为什么用「数组 + size」而不是 ByteArrayOutputStream？</b>
 * 因为取帧后要「丢弃前缀」，ByteArrayOutputStream 无法在不复制的前提下丢弃头部。
 * 这里用一个可扩容的 byte[] 加下标，取帧时把剩余字节左移，逻辑透明且不产生额外对象。
 * 缓冲区在空帧状态下复用同一个数组，长连接下不会有持续的内存增长。
 * <p>
 * <b>出错就抛异常而不是「尽量恢复」</b>：魔数不匹配说明流已经错位，
 * 此时任何猜测都可能把后面的正文当成头部，越猜越乱。让上层断开重连是唯一正确的处理。
 */
public final class FrameDecoder {

    /** 初始缓冲区 8KB，覆盖绝大多数聊天帧，避免频繁扩容 */
    private static final int INITIAL_CAPACITY = 8 * 1024;

    private byte[] buffer = new byte[INITIAL_CAPACITY];
    private int size;

    /** 累计产出的完整帧数，便于自测与统计 */
    private long decodedFrames;
    /** 累计处理过的字节数 */
    private long consumedBytes;

    /**
     * 灌入一段刚读到的字节，返回本次能完整还原的所有帧（可能 0 个、1 个或多个）。
     *
     * @param chunk 本次 read 到的数据，长度非 0
     * @return 完整帧列表，按到达顺序排列
     * @throws ProtocolException 魔数错位或长度字段非法
     */
    public List<Frame> feed(byte[] chunk) {
        if (chunk != null && chunk.length > 0) {
            ensureCapacity(size + chunk.length);
            System.arraycopy(chunk, 0, buffer, size, chunk.length);
            size += chunk.length;
        }
        return drain();
    }

    /**
     * 尝试从缓冲区里尽可能多地取出完整帧。
     * <p>
     * 每次只前移「一个帧」的长度，剩余数据左移，因此即使一次读到 1.6 条消息，
     * 也会先吐出 1 条完整帧，再把那 0.6 条留在缓冲区里。
     */
    public List<Frame> drain() {
        List<Frame> frames = new ArrayList<>();
        int cursor = 0;
        while (size - cursor >= Protocol.HEADER_LENGTH) {
            if (Protocol.isCorrupted(buffer, cursor)) {
                throw new ProtocolException("协议魔数错误，数据流已错位："
                        + Protocol.describeHeader(buffer, cursor));
            }
            int bodyLength = Protocol.readBodyLength(buffer, cursor);
            if (!Protocol.isValidBodyLength(bodyLength)) {
                throw new ProtocolException("正文长度字段非法：" + bodyLength
                        + "（允许范围 0~" + Protocol.MAX_BODY_LENGTH + "）");
            }
            if (size - cursor < Protocol.HEADER_LENGTH + bodyLength) {
                // 半包：正文还没读全，保留原样等下次 feed
                break;
            }
            int type = Protocol.readType(buffer, cursor);
            int bodyStart = cursor + Protocol.HEADER_LENGTH;
            byte[] body = new byte[bodyLength];
            System.arraycopy(buffer, bodyStart, body, 0, bodyLength);
            frames.add(new Frame(type, body));
            cursor = bodyStart + bodyLength;
        }

        if (cursor > 0) {
            decodedFrames += frames.size();
            consumedBytes += cursor;
            int remaining = size - cursor;
            if (remaining > 0) {
                System.arraycopy(buffer, cursor, buffer, 0, remaining);
            }
            size = remaining;
        }
        return frames;
    }

    /** 缓冲区里当前滞留的字节数（只有半包会滞留） */
    public int buffered() {
        return size;
    }

    /** 是否正处于「半包」状态：缓冲区有数据但不足以构成完整帧 */
    public boolean hasPartialFrame() {
        return size > 0;
    }

    public long decodedFrames() {
        return decodedFrames;
    }

    public long consumedBytes() {
        return consumedBytes;
    }

    /** 清空缓冲区，重连时调用 */
    public void reset() {
        size = 0;
    }

    private void ensureCapacity(int required) {
        if (required <= buffer.length) {
            return;
        }
        int capacity = buffer.length;
        while (capacity < required) {
            capacity <<= 1;
        }
        byte[] grown = new byte[capacity];
        System.arraycopy(buffer, 0, grown, 0, size);
        buffer = grown;
    }
}
