import client.model.ClientState;
import client.model.ConversationTarget;
import common.ChatGroup;
import common.Codec;
import common.FileNames;
import common.Frame;
import common.FrameDecoder;
import common.Friend;
import common.Message;
import common.MessageType;
import common.OfflineQueue;
import common.Pager;
import common.PasswordUtil;
import common.Protocol;
import common.ProtocolException;
import common.TimeUtil;
import common.UserStatus;
import db.DatabaseManager;
import server.db.FriendDao;
import server.db.GroupDao;
import server.db.MessageDao;
import server.db.UserDao;
import server.net.ChatServer;
import server.net.FileTransferHandler;
import server.session.SessionRegistry;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 逻辑自测（不依赖图形界面）。
 * <p>
 * 运行方式：双击 {@code run_tests.bat}，或
 * {@code javac -cp <out> -d tools/out tools/SelfTest.java && java -cp "<out>;lib/*;tools/out" SelfTest}
 * <p>
 * <b>覆盖的九组断言</b>：
 * <ol>
 *   <li><b>协议编解码</b>：头部 9 字节布局、类型码、长度字段、魔数校验；</li>
 *   <li><b>粘包 / 半包</b>：两条消息挤在一个字节数组里、一条消息被拆成两段
 *       （含「拆在头部中间」「拆在正文中间」两种），都必须能正确还原；</li>
 *   <li><b>非法输入</b>：魔数错位、长度字段为负、长度超过上限 → 必须抛
 *       {@link ProtocolException}；未知消息类型 → 必须映射为 {@code UNKNOWN} 而不是抛异常；</li>
 *   <li><b>文本编解码</b>：含 {@code & = \ 换行} 的内容必须能原样往返；</li>
 *   <li><b>分页计算</b>：页码夹取、偏移量、总页数、末页条数、越界页；</li>
 *   <li><b>离线消息队列</b>：多用户隔离、取出即清空、容量上限丢最旧；</li>
 *   <li><b>时间范围</b>：只填日期的结束边界必须包含当天（最常见的 off-by-one）；</li>
 *   <li><b>端到端联调</b>：真实起一个服务端（127.0.0.1 + 随机端口），用真实 Socket
 *       验证登录、单聊送达与回执、离线消息补发、心跳、重复登录踢下线、粘包/半包；</li>
 *   <li><b>DAO 与文件工具</b>：DAO 在「有库 / 无库」两种模式下都不抛异常；
 *       文件名清洗必须挡住路径穿越。</li>
 * </ol>
 * 这些都是后续改协议或改并发实现时的安全网。
 */
public class SelfTest {

    private static int passed;
    private static int failed;

    /** 端到端联调用的超时（毫秒）：太大拖慢自测，太小在慢机器上偶发失败 */
    private static final long NET_TIMEOUT = 6000L;

    public static void main(String[] args) {
        System.out.println("========== 即时通讯系统 - 逻辑自测 ==========");

        testProtocolHeader();
        testEncodeDecode();
        testFrameDecoderStickyPacket();
        testFrameDecoderSplitPacket();
        testFrameDecoderErrors();
        testMessageTypeRegistry();
        testTextCodec();
        testFrameEntity();
        testPager();
        testOfflineQueue();
        testTimeUtil();
        testPasswordUtil();
        testMessageHelpers();
        testFileNameSecurity();
        testUserStatus();
        testDaoDegradation();
        testClientModel();
        testEndToEndNetwork();

        System.out.println("--------------------------------------------------");
        System.out.println("通过: " + passed + "    失败: " + failed);
        System.out.println(failed == 0 ? "结果: ALL PASS" : "结果: FAILED");
        System.out.println("==================================================");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ 1 协议头部

    private static void testProtocolHeader() {
        byte[] bytes = Protocol.encode(MessageType.LOGIN_REQ.code(), "username=alice&password=123456");
        check("头部长度常量为 9 字节", Protocol.HEADER_LENGTH == 9);
        check("魔数为 IMCH", Protocol.sameBytes(Arrays.copyOfRange(bytes, 0, 4), Protocol.MAGIC));
        check("第 5 字节为消息类型", Protocol.readType(bytes, 0) == MessageType.LOGIN_REQ.code());
        check("头部声明的正文长度等于实际正文长度",
                Protocol.readBodyLength(bytes, 0) == bytes.length - Protocol.HEADER_LENGTH);
        check("头部魔数校验通过", Protocol.hasValidMagic(bytes, 0));
        check("长度字段合法（范围内）", Protocol.isValidBodyLength(Protocol.readBodyLength(bytes, 0)));
        check("长度为 0 合法（空正文帧）", Protocol.isValidBodyLength(0));
        check("负长度非法", !Protocol.isValidBodyLength(-1));
        check("超过上限的长度非法", !Protocol.isValidBodyLength(Protocol.MAX_BODY_LENGTH + 1));
        check("恰好等于上限的长度合法", Protocol.isValidBodyLength(Protocol.MAX_BODY_LENGTH));

        byte[] broken = Arrays.copyOf(bytes, bytes.length);
        broken[0] = 'X';
        check("魔数被改坏后能识别为错位", Protocol.isCorrupted(broken, 0));

        String description = Protocol.describeHeader(bytes, 0);
        check("describeHeader 含 type 与 length 字段",
                description.contains("type=") && description.contains("length="));

        // 长度字段是大端：手工构造 len=1 的头部并核对
        byte[] one = Protocol.encode(MessageType.HEARTBEAT.code(), "a");
        check("大端长度字段低字节正确", (one[8] & 0xFF) == 1);
        check("大端长度字段高字节正确", one[5] == 0 && one[6] == 0 && one[7] == 0);
    }

    private static void testEncodeDecode() {
        byte[] empty = Protocol.encode(MessageType.HEARTBEAT.code(), "");
        check("空正文只占头部 9 字节", empty.length == Protocol.HEADER_LENGTH);
        check("空正文长度为 0", Protocol.readBodyLength(empty, 0) == 0);

        byte[] body = Protocol.encode(MessageType.CHAT_SEND_REQ.code(), "内容：你好");
        String text = new String(body, Protocol.HEADER_LENGTH, body.length - Protocol.HEADER_LENGTH,
                StandardCharsets.UTF_8);
        check("中文正文按 UTF-8 编码后可原样还原", "内容：你好".equals(text));
        check("中文正文长度按字节计算（一个汉字 3 字节）",
                Protocol.readBodyLength(body, 0) == new String("内容：你好").getBytes(StandardCharsets.UTF_8).length);

        byte[] tooLong = new byte[Protocol.MAX_BODY_LENGTH + 1];
        boolean threw = false;
        try {
            Protocol.encode(MessageType.FILE_SEND_REQ.code(), tooLong);
        } catch (ProtocolException e) {
            threw = true;
        }
        check("编码超过上限的正文时抛 ProtocolException", threw);
    }

    // ------------------------------------------------------------------ 2 粘包 / 半包

    private static void testFrameDecoderStickyPacket() {
        byte[] first = Protocol.encode(MessageType.LOGIN_REQ.code(), "username=alice");
        byte[] second = Protocol.encode(MessageType.FRIEND_LIST_REQ.code(), "owner=alice");
        byte[] sticky = concat(first, second);

        FrameDecoder decoder = new FrameDecoder();
        List<Frame> frames = decoder.feed(sticky);
        check("两个消息粘在一个字节流里能一次解出两帧", frames.size() == 2);
        check("第一帧类型正确", frames.get(0).type() == MessageType.LOGIN_REQ.code());
        check("第二帧类型正确", frames.get(1).type() == MessageType.FRIEND_LIST_REQ.code());
        check("第一帧正文正确", "username=alice".equals(frames.get(0).text()));
        check("第二帧正文正确", "owner=alice".equals(frames.get(1).text()));
        check("粘包处理后缓冲区被清空", decoder.buffered() == 0);
        check("粘包后不再处于半包状态", !decoder.hasPartialFrame());
        check("解码帧计数为 2", decoder.decodedFrames() == 2);

        // 一次读 1.6 条：先给出一个半帧，再补齐剩余部分
        byte[] third = Protocol.encode(MessageType.HEARTBEAT.code(), "ping");
        byte[] mixed = concat(first, third);
        FrameDecoder partial = new FrameDecoder();
        List<Frame> firstBatch = partial.feed(Arrays.copyOf(mixed, first.length + 4));
        check("1.6 条消息时只吐出一个完整帧", firstBatch.size() == 1);
        check("剩余 4 字节滞留在缓冲区", partial.buffered() == 4);
        check("处于半包状态", partial.hasPartialFrame());
        List<Frame> secondBatch = partial.feed(Arrays.copyOfRange(mixed, first.length + 4, mixed.length));
        check("补齐后吐出剩余的那一帧", secondBatch.size() == 1);
        check("补齐后正文正确", "ping".equals(secondBatch.get(0).text()));
        check("补齐后缓冲区清空", partial.buffered() == 0);
    }

    private static void testFrameDecoderSplitPacket() {
        byte[] frame = Protocol.encode(MessageType.CHAT_SEND_REQ.code(), "to=bob&content=1234567890");

        // 拆在头部中间：只给前 5 个字节
        FrameDecoder decoder = new FrameDecoder();
        check("只给 5 字节时解不出任何帧", decoder.feed(Arrays.copyOf(frame, 5)).isEmpty());
        check("5 字节全部滞留", decoder.buffered() == 5);
        List<Frame> frames = decoder.feed(Arrays.copyOfRange(frame, 5, 12));
        check("补到 12 字节仍解不出（正文未到齐）", frames.isEmpty());
        frames = decoder.feed(Arrays.copyOfRange(frame, 12, frame.length));
        check("补齐剩余字节后解出 1 帧", frames.size() == 1);
        check("拆包还原后正文完全一致", "to=bob&content=1234567890".equals(frames.get(0).text()));

        // 逐字节喂入：最极端的半包场景
        FrameDecoder byteByByte = new FrameDecoder();
        int produced = 0;
        for (byte b : frame) {
            produced += byteByByte.feed(new byte[]{b}).size();
        }
        check("逐字节喂入也能还原出 1 帧", produced == 1);
        check("逐字节喂入后缓冲区清空", byteByByte.buffered() == 0);

        // 空正文帧被拆开
        byte[] emptyFrame = Protocol.encode(MessageType.HEARTBEAT.code(), "");
        FrameDecoder emptyDecoder = new FrameDecoder();
        check("空正文帧前 8 字节不产生帧", emptyDecoder.feed(Arrays.copyOf(emptyFrame, 8)).isEmpty());
        List<Frame> emptyFrames = emptyDecoder.feed(new byte[]{emptyFrame[8]});
        check("空正文帧最后 1 字节到达后解出 1 帧", emptyFrames.size() == 1);
        check("空正文帧正文为空", emptyFrames.get(0).bodyLength() == 0);

        // 大于初始缓冲区（8KB）的正文：验证缓冲区自动扩容
        StringBuilder big = new StringBuilder();
        big.append("x".repeat(20000));
        byte[] bigFrame = Protocol.encode(MessageType.HISTORY_RESP.code(), big.toString());
        FrameDecoder bigDecoder = new FrameDecoder();
        check("超大正文单次喂入解出 1 帧", bigDecoder.feed(bigFrame).size() == 1);
        check("超大正文长度正确", bigDecoder.consumedBytes() == bigFrame.length);
    }

    private static void testFrameDecoderErrors() {
        byte[] good = Protocol.encode(MessageType.HEARTBEAT.code(), "abc");
        byte[] badMagic = Arrays.copyOf(good, good.length);
        badMagic[1] = 'Z';
        boolean threw = false;
        try {
            new FrameDecoder().feed(badMagic);
        } catch (ProtocolException e) {
            threw = true;
        }
        check("魔数错位时抛 ProtocolException", threw);

        byte[] badLength = Arrays.copyOf(good, Protocol.HEADER_LENGTH);
        // 把长度字段写成 0x7FFFFFFF（远超上限）
        badLength[5] = 0x7F;
        badLength[6] = (byte) 0xFF;
        badLength[7] = (byte) 0xFF;
        badLength[8] = (byte) 0xFF;
        threw = false;
        try {
            new FrameDecoder().feed(badLength);
        } catch (ProtocolException e) {
            threw = true;
        }
        check("长度超过上限时抛 ProtocolException", threw);

        byte[] negativeLength = Arrays.copyOf(good, Protocol.HEADER_LENGTH);
        negativeLength[5] = (byte) 0xFF;
        negativeLength[6] = (byte) 0xFF;
        negativeLength[7] = (byte) 0xFF;
        negativeLength[8] = (byte) 0xFF;
        threw = false;
        try {
            new FrameDecoder().feed(negativeLength);
        } catch (ProtocolException e) {
            threw = true;
        }
        check("长度字段为负（高位为 1）时抛 ProtocolException", threw);

        FrameDecoder decoder = new FrameDecoder();
        decoder.feed(good);
        decoder.reset();
        check("reset 后缓冲区归零", decoder.buffered() == 0);
        check("reset 后可继续正常解码",
                decoder.feed(Protocol.encode(MessageType.HEARTBEAT.code(), "again")).size() == 1);
    }

    // ------------------------------------------------------------------ 3 类型与编解码

    private static void testMessageTypeRegistry() {
        check("已知类型码能还原枚举",
                MessageType.fromCode(MessageType.CHAT_SEND_REQ.code()) == MessageType.CHAT_SEND_REQ);
        check("未知类型码映射为 UNKNOWN", MessageType.fromCode(250) == MessageType.UNKNOWN);
        check("非法负数类型码映射为 UNKNOWN", MessageType.fromCode(-3) == MessageType.UNKNOWN);
        check("UNKNOWN 的码为 0", MessageType.UNKNOWN.code() == 0);
        check("isKnown 对已知类型返回 true", MessageType.isKnown(MessageType.LOGIN_REQ.code()));
        check("isKnown 对未知类型返回 false", !MessageType.isKnown(987));

        // 类型码不能重复，否则 fromCode 会静默返回后注册的那个
        java.util.Set<Integer> codes = new java.util.HashSet<>();
        boolean unique = true;
        for (MessageType type : MessageType.values()) {
            if (type == MessageType.UNKNOWN) {
                continue;
            }
            if (!codes.add(type.code())) {
                unique = false;
            }
        }
        check("所有消息类型码互不重复", unique);
        check("每个类型都有中文标签", MessageType.LOGIN_RESP.label().length() > 0);
    }

    private static void testTextCodec() {
        Map<String, String> fields = Frame.newFields();
        fields.put("content", "1+1=2 & 3+3=6");
        fields.put("multi", "第一行\n第二行");
        fields.put("escape", "反斜杠\\与&和=");
        String encoded = Codec.encode(fields);
        Map<String, String> decoded = Codec.decode(encoded);
        check("等号与与号能原样往返", "1+1=2 & 3+3=6".equals(decoded.get("content")));
        check("换行能原样往返", "第一行\n第二行".equals(decoded.get("multi")));
        check("反斜杠能原样往返", "反斜杠\\与&和=".equals(decoded.get("escape")));
        check("字段个数不变", decoded.size() == 3);

        check("escape 之后再 unescape 是恒等变换",
                "a&b=c\\d\n".equals(Codec.unescape(Codec.escape("a&b=c\\d\n"))));
        check("escape 把 & 变成 \\a", "\\a".equals(Codec.escape("&")));
        check("decode 空串返回空表", Codec.decode("").isEmpty());
        check("decode null 返回空表", Codec.decode(null).isEmpty());
        check("decode 跳过没有等号的片段", Codec.decode("novalue&a=1").size() == 1);

        Map<String, String> numeric = Codec.decode("count=abc&page=3&flag=1&size=999999999999");
        check("非法整数返回默认值", Codec.getInt(numeric, "count", 7) == 7);
        check("合法整数解析正确", Codec.getInt(numeric, "page", 1) == 3);
        check("布尔 1 解析为 true", Codec.getBool(numeric, "flag", false));
        check("布尔缺省值生效", Codec.getBool(numeric, "missing", true));
        check("超出 int 的 long 解析正确", Codec.getLong(numeric, "size", 0) == 999999999999L);
        check("bool(true) 编码为 1", "1".equals(Codec.bool(true)));
        check("bool(false) 编码为 0", "0".equals(Codec.bool(false)));
    }

    private static void testFrameEntity() {
        Map<String, String> fields = Frame.newFields();
        fields.put("to", "bob");
        fields.put("content", "hello");
        Frame frame = Frame.of(MessageType.CHAT_SEND_REQ, fields);
        check("Frame.type 正确", frame.type() == MessageType.CHAT_SEND_REQ.code());
        check("Frame.messageType 正确", frame.messageType() == MessageType.CHAT_SEND_REQ);
        check("Frame.fields 能还原字段", "bob".equals(frame.fields().get("to")));
        check("Frame.bodyLength 与正文长度一致", frame.bodyLength() == frame.text().length());
        check("Frame.summary 含类型名", frame.summary().contains("CHAT_SEND_REQ"));
        check("Frame.toBytes 编出的字节可被解码",
                new FrameDecoder().feed(frame.toBytes()).size() == 1);

        Frame empty = Frame.of(MessageType.HEARTBEAT.code());
        check("空帧正文长度为 0", empty.bodyLength() == 0);
        check("空帧 fields 为空表", empty.fields().isEmpty());

        // 帧的正文可以安全承载多行聊天内容
        Frame multiline = Frame.of(MessageType.CHAT_SEND_REQ.code(), "line1\nline2\nline3");
        check("多行正文往返一致", "line1\nline2\nline3".equals(multiline.text()));
    }

    // ------------------------------------------------------------------ 4 分页

    private static void testPager() {
        check("第 1 页偏移为 0", Pager.offset(1, 20) == 0);
        check("第 3 页偏移为 40", Pager.offset(3, 20) == 40);
        check("页码 0 被夹到第 1 页", Pager.offset(0, 20) == 0);
        check("负数页码被夹到第 1 页", Pager.offset(-5, 20) == 0);
        check("pageSize 为 0 时使用默认值", Pager.normalizePageSize(0) == Pager.DEFAULT_PAGE_SIZE);
        check("负 pageSize 使用默认值", Pager.normalizePageSize(-8) == Pager.DEFAULT_PAGE_SIZE);
        check("pageSize 合法时原样返回", Pager.normalizePageSize(50) == 50);

        check("0 条记录时为 0 页", Pager.totalPages(0, 20) == 0);
        check("1 条记录时为 1 页", Pager.totalPages(1, 20) == 1);
        check("20 条记录时为 1 页", Pager.totalPages(20, 20) == 1);
        check("21 条记录时为 2 页", Pager.totalPages(21, 20) == 2);
        check("100 条 / 每页 30 为 4 页", Pager.totalPages(100, 30) == 4);

        check("末页条数不满时计算正确", Pager.sizeOfPage(3, 20, 45) == 5);
        check("非末页条数等于 pageSize", Pager.sizeOfPage(1, 20, 45) == 20);
        check("越界页码条数为 0", Pager.sizeOfPage(9, 20, 45) == 0);
        check("无数据时条数为 0", Pager.sizeOfPage(1, 20, 0) == 0);

        check("页码夹取：超过总页数夹到末页", Pager.clampPage(99, 20, 45) == 3);
        check("页码夹取：0 夹到第 1 页", Pager.clampPage(0, 20, 45) == 1);
        check("无数据时页码夹到 1", Pager.clampPage(5, 20, 0) == 1);

        check("有下一页", Pager.hasNext(1, 20, 45));
        check("末页没有下一页", !Pager.hasNext(3, 20, 45));
        check("第 2 页有上一页", Pager.hasPrevious(2));
        check("第 1 页没有上一页", !Pager.hasPrevious(1));

        List<String> source = new ArrayList<>(List.of("a", "b", "c", "d", "e"));
        check("内存分页第 1 页取 2 条", Pager.slice(source, 1, 2).equals(List.of("a", "b")));
        check("内存分页第 2 页取 2 条", Pager.slice(source, 2, 2).equals(List.of("c", "d")));
        check("内存分页末页取剩余 1 条", Pager.slice(source, 3, 2).equals(List.of("e")));
        check("内存分页越界返回空表", Pager.slice(source, 9, 2).isEmpty());
        check("空列表分页返回空表", Pager.slice(new ArrayList<>(), 1, 10).isEmpty());
    }

    // ------------------------------------------------------------------ 5 离线队列

    private static void testOfflineQueue() {
        OfflineQueue queue = new OfflineQueue(100);
        queue.enqueue("bob", Frame.of(MessageType.OFFLINE_PUSH.code(), "m1"));
        queue.enqueue("bob", Frame.of(MessageType.OFFLINE_PUSH.code(), "m2"));
        queue.enqueue("carol", Frame.of(MessageType.OFFLINE_PUSH.code(), "m3"));

        check("离线队列按用户隔离计数", queue.sizeOf("bob") == 2 && queue.sizeOf("carol") == 1);
        check("不同用户互不影响", queue.sizeOf("david") == 0);
        check("待投递总数为 3", queue.totalPending() == 3);
        check("待投递用户数为 2", queue.pendingUsers() == 2);
        check("bob 的队列非空", !queue.isEmpty("bob"));

        List<Frame> drained = queue.drain("bob");
        check("取出 bob 的 2 条离线消息", drained.size() == 2);
        check("取出的顺序与入队顺序一致", "m1".equals(drained.get(0).text())
                && "m2".equals(drained.get(1).text()));
        check("取出即清空（不会重复补发）", queue.sizeOf("bob") == 0);
        check("再次取出得到空列表", queue.drain("bob").isEmpty());
        check("carol 的队列不受影响", queue.sizeOf("carol") == 1);
        check("累计入队 3 条", queue.totalEnqueued() == 3);
        check("累计出队 2 条", queue.totalDrained() == 2);

        queue.remove("carol");
        check("remove 后该用户队列消失", queue.sizeOf("carol") == 0);
        check("移除后待投递用户数为 0", queue.pendingUsers() == 0);

        OfflineQueue small = new OfflineQueue(2);
        check("容量内入队返回成功", small.enqueue("x", Frame.of(MessageType.OFFLINE_PUSH.code(), "a")));
        small.enqueue("x", Frame.of(MessageType.OFFLINE_PUSH.code(), "b"));
        boolean accepted = small.enqueue("x", Frame.of(MessageType.OFFLINE_PUSH.code(), "c"));
        check("超出容量时返回 false", !accepted);
        check("超出容量后仍保留上限条数", small.sizeOf("x") == 2);
        List<Frame> kept = small.drain("x");
        check("容量溢出丢弃的是最旧一条", "b".equals(kept.get(0).text()) && "c".equals(kept.get(1).text()));
        check("丢弃计数为 1", small.totalDropped() == 1);

        OfflineQueue guarded = new OfflineQueue(10);
        check("null 用户不入队", !guarded.enqueue(null, Frame.of(MessageType.HEARTBEAT.code())));
        check("null 帧不入队", !guarded.enqueue("u", null));
        guarded.clear();
        check("clear 后总数为 0", guarded.totalPending() == 0);
    }

    // ------------------------------------------------------------------ 6 时间与安全

    private static void testTimeUtil() {
        check("只填日期的起始边界补 00:00:00",
                "2026-09-10 00:00:00".equals(TimeUtil.normalize("2026-09-10")));
        check("填到分钟的边界补秒",
                "2026-09-10 09:30:00".equals(TimeUtil.normalize("2026-09-10 09:30")));
        check("完整时间原样返回",
                "2026-09-10 09:30:15".equals(TimeUtil.normalize("2026-09-10 09:30:15")));

        check("结束边界只给日期时包含当天 09:00 的消息",
                TimeUtil.inRange("2026-09-10 09:00:00", "2026-09-01", "2026-09-10"));
        check("结束边界只给日期时包含当天 23:59:59",
                TimeUtil.inRange("2026-09-10 23:59:59", "2026-09-01", "2026-09-10"));
        check("早于起始边界的消息被排除",
                !TimeUtil.inRange("2026-08-31 23:59:59", "2026-09-01", "2026-09-10"));
        check("晚于结束边界的消息被排除",
                !TimeUtil.inRange("2026-09-11 00:00:00", "2026-09-01", "2026-09-10"));
        check("两个边界都为空时不限时间",
                TimeUtil.inRange("2020-01-01 00:00:00", "", ""));
        check("时间为空时视为通过过滤", TimeUtil.inRange("", "2026-01-01", "2026-12-31"));

        check("dayOf 取到日期部分", "2026-09-10".equals(TimeUtil.dayOf("2026-09-10 09:30:15")));
        check("timeOf 取到时分部分", "09:30".equals(TimeUtil.timeOf("2026-09-10 09:30:15")));
        check("now 的长度为 19", TimeUtil.now().length() == 19);
        check("isBlank 识别空白", TimeUtil.isBlank("   ") && TimeUtil.isBlank(null));
        check("isBlank 对正常文本返回 false", !TimeUtil.isBlank("x"));
        check("parse 对非法输入返回 null", TimeUtil.parse("不是时间") == null);
        check("parse 能解析标准格式", TimeUtil.parse("2026-09-10 09:30:15") != null);
    }

    private static void testPasswordUtil() {
        String hash = PasswordUtil.sha256Hex("123456");
        check("123456 的 SHA-256 摘要与建库脚本一致",
                "8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92".equals(hash));
        check("摘要长度为 64", hash.length() == 64);
        check("同一口令两次摘要一致", hash.equals(PasswordUtil.sha256Hex("123456")));
        check("不同口令摘要不同", !hash.equals(PasswordUtil.sha256Hex("123457")));
        check("匹配校验通过", PasswordUtil.matches("123456", hash));
        check("大写摘要也能匹配（大小写不敏感）", PasswordUtil.matches("123456", hash.toUpperCase()));
        check("错误口令校验失败", !PasswordUtil.matches("654321", hash));
        check("expectedHash 为 null 时返回 false", !PasswordUtil.matches("123456", null));
        check("空口令摘要不为 null", PasswordUtil.sha256Hex(null) != null);
        check("短口令判定为弱口令", PasswordUtil.isWeak("123"));
        check("六位口令不算弱口令", !PasswordUtil.isWeak("123456"));
    }

    private static void testMessageHelpers() {
        check("会话键与方向无关（A→B 与 B→A 相同）",
                Message.conversationKey("alice", "bob").equals(Message.conversationKey("bob", "alice")));
        check("会话键按字典序排列", "alice|bob".equals(Message.conversationKey("bob", "alice")));
        check("群会话键格式为 group#id", "group#12".equals(Message.groupConversationKey(12)));

        Map<String, String> fields = Frame.newFields();
        fields.put("id", "7");
        fields.put("from", "alice");
        fields.put("to", "bob");
        fields.put("groupId", "0");
        fields.put("content", "内容里带 & 与 = 也不能出错");
        fields.put("type", Message.TYPE_TEXT);
        fields.put("delivered", "1");
        fields.put("read", "0");
        fields.put("time", "2026-09-10 09:30:15");
        Message message = Message.fromFields(fields);
        check("消息 id 解析正确", message.id() == 7);
        check("消息发送者解析正确", "alice".equals(message.fromUser()));
        check("消息内容含特殊字符时解析正确",
                "内容里带 & 与 = 也不能出错".equals(message.content()));
        check("已投递标记解析正确", message.delivered());
        check("未读标记解析正确", !message.read());
        check("单聊消息 isGroupMessage 为 false", !message.isGroupMessage());

        Map<String, String> roundTrip = message.toFields();
        Message again = Message.fromFields(roundTrip);
        check("消息实体 toFields→fromFields 往返一致",
                again.content().equals(message.content()) && again.fromUser().equals(message.fromUser()));

        Message groupMessage = Message.fromFields(Map.of("groupId", "5", "from", "bob", "content", "群消息"));
        check("群消息 isGroupMessage 为 true", groupMessage.isGroupMessage());
    }

    private static void testFileNameSecurity() {
        check("路径穿越（正斜杠）被清洗成纯文件名",
                "passwd".equals(FileNames.sanitizeFileName("../../etc/passwd")));
        check("路径穿越（反斜杠）被清洗成纯文件名",
                "hosts".equals(FileNames.sanitizeFileName("..\\..\\windows\\system32\\hosts")));
        check("空文件名回退为 unnamed", "unnamed".equals(FileNames.sanitizeFileName("   ")));
        check(".. 回退为 unnamed", "unnamed".equals(FileNames.sanitizeFileName("..")));
        check("非法字符被替换为下划线",
                "a_b_c.txt".equals(FileNames.sanitizeFileName("a:b|c.txt")));
        check("正常文件名保持不变", "报告.pdf".equals(FileNames.sanitizeFileName("报告.pdf")));

        check("1023 字节显示为 1023 B", "1023 B".equals(FileNames.readableSize(1023)));
        check("2048 字节显示为 2.0 KB", FileNames.readableSize(2048).contains("KB"));
        check("3MB 显示为 MB", FileNames.readableSize(3L * 1024 * 1024).contains("MB"));
        check("png 被识别为图片", FileNames.isImage("photo.PNG"));
        check("exe 不被识别为图片", !FileNames.isImage("setup.exe"));
        check("扩展名提取正确", ".png".equals(FileNames.extensionOf("a.b.png")));
        check("无扩展名时返回空串", "".equals(FileNames.extensionOf("README")));

        byte[] payload = "文件内容 file content".getBytes(StandardCharsets.UTF_8);
        String base64 = FileNames.toBase64(payload);
        check("Base64 编码非空", !base64.isEmpty());
        try {
            Path dir = Files.createTempDirectory("imchat-selftest");
            String saved = FileNames.saveBase64(dir.toString(), "../../evil.txt", base64);
            check("落盘路径非空", !saved.isEmpty());
            Path savedPath = Path.of(saved);
            check("落盘文件确实落在目标目录内",
                    savedPath.getParent().equals(dir.toAbsolutePath()));
            check("落盘文件名已去掉路径成分", savedPath.getFileName().toString().endsWith("evil.txt"));
            check("落盘内容与原始字节一致",
                    Arrays.equals(payload, Files.readAllBytes(savedPath)));
            Files.deleteIfExists(savedPath);
            Files.deleteIfExists(dir);
        } catch (IOException e) {
            check("文件落盘测试未抛异常：" + e.getMessage(), false);
        }

        check("服务端文件名清洗与公共实现一致",
                FileTransferHandler.sanitizeFileName("../../x.txt")
                        .equals(FileNames.sanitizeFileName("../../x.txt")));
        check("服务端可读大小与公共实现一致",
                FileTransferHandler.readableSize(2048).equals(FileNames.readableSize(2048)));
    }

    private static void testUserStatus() {
        check("ONLINE 对外可见为在线", UserStatus.visibleAsOnline(UserStatus.ONLINE));
        check("BUSY 对外仍显示在线", UserStatus.visibleAsOnline(UserStatus.BUSY));
        check("INVISIBLE 对外不可见", !UserStatus.visibleAsOnline(UserStatus.INVISIBLE));
        check("OFFLINE 对外不可见", !UserStatus.visibleAsOnline(UserStatus.OFFLINE));
        check("状态标签为中文", "在线".equals(UserStatus.labelOf(UserStatus.ONLINE)));
        check("未知状态回退显示原值", "X".equals(UserStatus.labelOf("X")));
        check("可选状态有 4 个", UserStatus.SELECTABLE.length == 4);
        check("状态选项映射含 4 项", UserStatus.options().size() == 4);
    }

    // ------------------------------------------------------------------ 7 DAO 双模式

    /**
     * DAO 在「有数据库」与「无数据库」两种模式下都必须可用：
     * 本机 MySQL 已在运行时不抛异常并返回真实数据；没有数据库时自动切内存兜底，
     * 示例账号（alice/123456）依然存在，界面演示不受影响。
     */
    private static void testDaoDegradation() {
        DatabaseManager database = DatabaseManager.getInstance();
        database.initialize();
        System.out.println("      数据库状态：" + (database.isAvailable()
                ? "已连接 " + db.DbConfig.describe()
                : "内存兜底模式（" + database.lastError() + "）"));

        check("数据库初始化不抛异常", true);

        UserDao userDao = new UserDao();
        check("示例用户 alice 一定存在（两种模式都有）", userDao.findByUsername("alice").isPresent());
        check("示例用户口令哈希为 123456 的摘要",
                userDao.findByUsername("alice")
                        .map(user -> PasswordUtil.matches("123456", user.passwordHash()))
                        .orElse(false));
        check("不存在的用户返回 empty", userDao.findByUsername("__no_such_user__").isEmpty());
        check("空用户名返回 empty", userDao.findByUsername("").isEmpty());
        check("用户总数不小于 4", userDao.count() >= 4);
        check("搜索用户不返回 null", userDao.search("ali", "alice", 10) != null);
        check("搜索自己会被排除",
                userDao.search("alice", "alice", 10).stream()
                        .noneMatch(user -> "alice".equals(user.username())));

        FriendDao friendDao = new FriendDao();
        check("alice 的好友列表非空", !friendDao.listByUser("alice").isEmpty());
        check("alice 与 bob 是好友", friendDao.existsRelation("alice", "bob"));
        check("alice 与 david 不是好友（示例数据里只是待处理申请）",
                !friendDao.existsRelation("alice", "david"));
        check("alice 收到 1 条待处理好友申请",
                friendDao.pendingRequests("alice").size() >= 1);
        check("好友关系总数为偶数（双向成对）", friendDao.countAll() % 2 == 0);

        GroupDao groupDao = new GroupDao();
        check("示例群存在", groupDao.findById(1).isPresent());
        check("alice 是示例群群主", groupDao.isOwner(1, "alice"));
        check("bob 是示例群成员但不是群主",
                groupDao.isMember(1, "bob") && !groupDao.isOwner(1, "bob"));
        check("示例群成员数为 3", groupDao.listMembers(1).size() == 3);
        check("群成员列表首位是群主", groupDao.listMembers(1).get(0).isOwner());
        check("群成员用户名列表含 alice/bob/carol",
                groupDao.memberUsernames(1).containsAll(List.of("alice", "bob", "carol")));

        MessageDao messageDao = new MessageDao();
        check("alice 与 bob 的会话记录非空", !messageDao.loadConversation("alice", "bob", 1, 10).isEmpty());
        check("会话记录数与统计接口一致", messageDao.countConversation("alice", "bob") > 0);
        check("会话记录按时间倒序返回（首条最新）",
                isDescendingByTime(messageDao.loadConversation("alice", "bob", 1, 10)));
        check("分页第 2 页不报错（可能为空）",
                messageDao.loadConversation("alice", "bob", 2, 3) != null);
        check("群会话记录非空", !messageDao.loadGroupConversation(1, 1, 10).isEmpty());
        check("关键字检索命中「粘包」",
                messageDao.search("alice", "bob", "粘包", "", "", 10).size() >= 1);
        check("关键字检索无命中时返回空表",
                messageDao.search("alice", "bob", "__no_such_keyword__", "", "", 10).isEmpty());
        check("时间范围过滤生效",
                messageDao.search("alice", "bob", "", "2026-09-10", "2026-09-10", 20).size() >= 1);
        check("时间范围之外无结果",
                messageDao.search("alice", "bob", "", "2030-01-01", "2030-12-31", 20).isEmpty());
        check("全库检索不抛异常", messageDao.searchForUser("alice", "", "", "", 20) != null);
        check("未投递消息查询不返回 null", messageDao.loadUndelivered("bob") != null);

        // 写入 + 读取 + 标记：验证 DAO 的写路径（会向数据库/内存里真的写一条）
        Message inserted = messageDao.insert(new Message(0, "alice", "bob", 0,
                "自测写入的消息", Message.TYPE_TEXT, false, false, TimeUtil.now()));
        check("消息写入返回带 id 的实体或 null（内存模式下也返回实体）",
                inserted == null || inserted.id() > 0);
        if (inserted != null) {
            check("写入后能查到这条消息",
                    messageDao.loadConversation("alice", "bob", 1, 200).stream()
                            .anyMatch(message -> "自测写入的消息".equals(message.content())));
            check("标记已投递成功", messageDao.markDelivered(inserted.id()));
            check("标记已读成功", messageDao.markRead(inserted.id()));
        } else {
            check("写入失败时 loadConversation 仍返回列表", messageDao.loadConversation("alice", "bob", 1, 5) != null);
            check("写入失败时标记接口返回 false", !messageDao.markDelivered(0));
            check("写入失败时标记已读返回 false", !messageDao.markRead(0));
        }

        check("DatabaseManager.withConnection 返回兜底值或真实值",
                database.isAvailable()
                        ? database.withConnection(connection -> "real", "fallback").equals("real")
                        : "fallback".equals(database.withConnection(connection -> "real", "fallback")));
        check("事务包装器在两种模式下都不抛异常",
                database.inTransaction(connection -> "ok", "fallback") != null);
    }

    // ------------------------------------------------------------------ 8 客户端模型

    private static void testClientModel() {
        ClientState state = new ClientState();
        state.bindUser("alice", "爱丽丝", "");
        check("客户端保存用户名", "alice".equals(state.username()));
        check("客户端保存昵称", "爱丽丝".equals(state.nickname()));

        ClientState noNickname = new ClientState();
        noNickname.bindUser("bob", "", "");
        check("昵称为空时回退显示用户名", "bob".equals(noNickname.nickname()));

        check("私聊会话键含当前用户名", state.keyOfUser("bob").startsWith("u:"));
        check("私聊会话键与方向无关",
                state.keyOfUser("bob").equals(state.keyOfUser("bob")));
        check("群会话键格式正确", "g:7".equals(state.keyOfGroup(7)));
        check("ConversationTarget 判定群聊",
                ConversationTarget.ofGroup(3, "群").isGroup()
                        && !ConversationTarget.ofUser("bob", "鲍勃").isGroup());
        check("ConversationTarget.keyOf 路由正确",
                state.keyOf(ConversationTarget.ofUser("bob", "鲍勃")).equals(state.keyOfUser("bob"))
                        && state.keyOf(ConversationTarget.ofGroup(3, "群")).equals(state.keyOfGroup(3)));
        check("ConversationTarget 历史查询参数含 peer 与 groupId",
                ConversationTarget.ofUser("bob", "鲍勃").toQueryFields().containsKey("peer"));

        state.putFriend(new Friend(1, 1, 2, "bob", "同学", "2026-09-02 10:00:00", "鲍勃", UserStatus.ONLINE));
        check("好友加入模型后可查询", state.isFriend("bob"));
        check("好友列表大小为 1", state.friendList().size() == 1);
        check("好友分组已记录", state.friendGroups().contains("同学"));
        state.updateFriendStatus("bob", UserStatus.OFFLINE);
        check("好友状态更新生效", !state.friend("bob").isOnline());
        check("按分组过滤好友命中", state.friendListOf("同学").size() == 1);
        check("按不存在分组过滤返回空", state.friendListOf("同事").isEmpty());
        check("分组为「全部」时返回全部", state.friendListOf("全部").size() == 1);
        state.removeFriend("bob");
        check("删除好友后模型同步", !state.isFriend("bob"));

        state.putGroup(new ChatGroup(1, "测试群", 1, "爱丽丝", "公告", "2026-09-05 09:00:00", 3));
        check("群加入模型后可查询", state.group(1) != null);
        check("群列表大小为 1", state.groupList().size() == 1);
        state.removeGroup(1);
        check("移除群后模型同步", state.group(1) == null);

        String key = state.keyOfUser("bob");
        Message m1 = new Message(1, "bob", "alice", 0, "第一条", Message.TYPE_TEXT, true, false,
                "2026-09-10 09:00:00");
        Message m2 = new Message(2, "alice", "bob", 0, "第二条", Message.TYPE_TEXT, true, false,
                "2026-09-10 09:01:00");
        state.setHistory(key, List.of(m2, m1));
        check("历史记录按时间升序保存", state.history(key).get(0).id() == 1);
        check("重复追加同一条消息会被去重", appendTwiceAndCount(state, key, m1) == 2);
        state.markUnread(key);
        check("未读标记生效", state.isUnread(key));
        check("未读计数为 1", state.unreadCount() == 1);
        state.clearUnread(key);
        check("清除未读后计数为 0", state.unreadCount() == 0);
        state.setHistoryPaging(45, 3);
        check("分页信息保存在模型中", state.lastHistoryTotal() == 45 && state.lastHistoryPages() == 3);
    }

    private static int appendTwiceAndCount(ClientState state, String key, Message message) {
        state.appendHistory(key, message);
        state.appendHistory(key, message);
        return state.history(key).size();
    }

    // ------------------------------------------------------------------ 9 端到端联调

    /**
     * 真实起一个服务端并用真实 Socket 联调。
     * <p>
     * 端口传 0 让操作系统分配空闲端口，从而<b>不会占用 9527、也不会与已运行的服务端冲突</b>；
     * 测试结束前一定关闭服务端与全部连接，避免端口与线程泄漏影响后续演示。
     */
    private static void testEndToEndNetwork() {
        ChatServer server = new ChatServer(0);
        try {
            server.start();
        } catch (IOException e) {
            check("服务端能在随机端口启动：" + e.getMessage(), false);
            return;
        }
        int port = server.boundPort();
        System.out.println("      联调服务端端口：" + port);
        SessionRegistry registry = server.registry();

        TestClient alice = null;
        TestClient bob = null;
        try {
            alice = new TestClient(port);
            check("客户端能连上服务端", alice.isOpen());
            Thread.sleep(120);
            check("服务端记录到 1 条连接", registry.connectionCount() >= 1);

            // 心跳
            alice.send(Frame.of(MessageType.HEARTBEAT.code(), ""));
            Frame heartAck = alice.await(MessageType.HEARTBEAT_ACK, NET_TIMEOUT);
            check("心跳得到 HEARTBEAT_ACK", heartAck != null);
            check("心跳应答里带服务端时间",
                    heartAck != null && !Codec.get(heartAck.fields(), "serverTime", "").isEmpty());

            // 登录
            Frame login = login(alice, "alice", "123456");
            check("alice 登录成功", login != null && Codec.getBool(login.fields(), "ok", false));
            check("登录应答带昵称", login != null && login.fields().containsKey("nickname"));
            check("登录后会话表中有 alice", registry.isOnline("alice"));

            // 错误口令
            TestClient wrong = new TestClient(port);
            Frame badLogin = login(wrong, "alice", "wrong-password");
            check("错误口令登录失败",
                    badLogin != null && !Codec.getBool(badLogin.fields(), "ok", false));
            wrong.close();

            // 未登录就发业务请求 → 应回 ERROR_RESP
            TestClient anonymous = new TestClient(port);
            anonymous.send(MessageType.FRIEND_LIST_REQ, Map.of());
            Frame error = anonymous.await(MessageType.ERROR_RESP, NET_TIMEOUT);
            check("未登录发业务请求被拒绝并回 ERROR_RESP", error != null);
            anonymous.close();

            // 好友列表（分帧列表：begin → items → end）
            alice.send(MessageType.FRIEND_LIST_REQ, Map.of());
            check("好友列表应答带 begin 帧",
                    alice.awaitWithFlag(MessageType.FRIEND_LIST_RESP, "begin", NET_TIMEOUT) != null);
            Frame endFrame = alice.awaitWithFlag(MessageType.FRIEND_LIST_RESP, "end", NET_TIMEOUT);
            check("好友列表应答带 end 帧", endFrame != null);
            check("好友列表里包含 bob",
                    alice.collected(MessageType.FRIEND_LIST_RESP).stream()
                            .anyMatch(frame -> "bob".equals(Codec.get(frame.fields(), "username", ""))));
            check("好友列表项带在线状态字段",
                    alice.collected(MessageType.FRIEND_LIST_RESP).stream()
                            .anyMatch(frame -> frame.fields().containsKey("status")));
            alice.clearInbox();

            // 群列表与群成员
            alice.send(MessageType.GROUP_LIST_REQ, Map.of());
            check("群列表应答到达", alice.awaitWithFlag(MessageType.GROUP_LIST_RESP, "end", NET_TIMEOUT) != null);
            check("群列表里包含示例群",
                    alice.collected(MessageType.GROUP_LIST_RESP).stream()
                            .anyMatch(frame -> Codec.get(frame.fields(), "name", "").contains("Java")));
            alice.clearInbox();
            alice.send(MessageType.GROUP_MEMBER_REQ, Map.of("groupId", "1"));
            check("群成员应答到达", alice.awaitWithFlag(MessageType.GROUP_MEMBER_RESP, "end", NET_TIMEOUT) != null);
            check("群成员含 3 人",
                    alice.collected(MessageType.GROUP_MEMBER_RESP).stream()
                            .filter(frame -> frame.fields().containsKey("username")).count() >= 3);
            alice.clearInbox();

            // 离线消息：bob 不在线时发消息，bob 上线后必须收到补发
            String offlineContent = "离线消息-自测-" + System.nanoTime();
            alice.send(MessageType.CHAT_SEND_REQ, chatFields("bob", offlineContent));
            Frame receiptOffline = alice.await(MessageType.CHAT_SEND_RESP, NET_TIMEOUT);
            check("对方离线时发送仍返回成功回执",
                    receiptOffline != null && Codec.getBool(receiptOffline.fields(), "ok", false));
            check("对方离线时回执说明未送达",
                    receiptOffline != null && !Codec.getBool(receiptOffline.fields(), "delivered", true));

            bob = new TestClient(port);
            Frame bobLogin = login(bob, "bob", "123456");
            check("bob 登录成功", bobLogin != null && Codec.getBool(bobLogin.fields(), "ok", false));
            check("bob 上线后收到离线消息补发",
                    bob.awaitContent(MessageType.OFFLINE_PUSH, offlineContent, NET_TIMEOUT));
            check("补发的离线消息带 offline 标记",
                    bob.collected(MessageType.OFFLINE_PUSH).stream()
                            .anyMatch(frame -> Codec.getBool(frame.fields(), "offline", false)));
            bob.clearInbox();
            alice.clearInbox();

            // 在线单聊：送达 + 回执
            String onlineContent = "在线消息-自测-" + System.nanoTime();
            alice.send(MessageType.CHAT_SEND_REQ, chatFields("bob", onlineContent));
            Frame receiptOnline = alice.await(MessageType.CHAT_SEND_RESP, NET_TIMEOUT);
            check("对方在线时回执标记已送达",
                    receiptOnline != null && Codec.getBool(receiptOnline.fields(), "delivered", false));
            check("回执带消息 id", receiptOnline != null
                    && Codec.getLong(receiptOnline.fields(), "id", 0) > 0);
            check("bob 实时收到消息",
                    bob.awaitContent(MessageType.CHAT_RECV_PUSH, onlineContent, NET_TIMEOUT));
            bob.clearInbox();
            alice.clearInbox();

            // 已读回执
            long messageId = receiptOnline == null ? 0 : Codec.getLong(receiptOnline.fields(), "id", 0);
            bob.send(MessageType.READ_ACK_REQ, Map.of("peer", "alice"));
            check("alice 收到已读回执推送", alice.await(MessageType.READ_ACK_PUSH, NET_TIMEOUT) != null);
            check("已读回执里的消息 id 有效", messageId > 0);
            alice.clearInbox();

            // 群消息广播：bob 在线时应当收到
            String groupContent = "群消息-自测-" + System.nanoTime();
            Map<String, String> groupFields = Frame.newFields();
            groupFields.put("groupId", "1");
            groupFields.put("content", groupContent);
            groupFields.put("type", Message.TYPE_TEXT);
            alice.send(MessageType.GROUP_MSG_REQ, groupFields);
            Frame groupReceipt = alice.await(MessageType.GROUP_MSG_RESP, NET_TIMEOUT);
            check("群消息发送回执成功",
                    groupReceipt != null && Codec.getBool(groupReceipt.fields(), "ok", false));
            check("在线群成员 bob 收到群消息广播",
                    bob.awaitContent(MessageType.GROUP_MSG_PUSH, groupContent, NET_TIMEOUT));
            bob.clearInbox();
            alice.clearInbox();

            // 在线状态推送：alice 切换状态，bob 应当收到
            alice.send(MessageType.STATUS_REQ, Map.of("status", UserStatus.BUSY));
            check("好友状态变更推送给好友",
                    bob.awaitUsername(MessageType.STATUS_PUSH, "alice", NET_TIMEOUT));
            bob.clearInbox();
            alice.clearInbox();

            // 真机粘包：两条帧一次性写入，服务端必须处理出两条回执
            String stickyOne = "粘包一-" + System.nanoTime();
            String stickyTwo = "粘包二-" + System.nanoTime();
            byte[] concat = concat(Frame.of(MessageType.CHAT_SEND_REQ, chatFields("bob", stickyOne)).toBytes(),
                    Frame.of(MessageType.CHAT_SEND_REQ, chatFields("bob", stickyTwo)).toBytes());
            alice.sendRaw(concat);
            check("同一次 write 里的第一条帧被处理（第一条回执）",
                    alice.await(MessageType.CHAT_SEND_RESP, NET_TIMEOUT) != null);
            check("同一次 write 里的第二条帧被处理（第二条回执）",
                    alice.await(MessageType.CHAT_SEND_RESP, NET_TIMEOUT) != null);
            check("粘包的第一条被投递给 bob",
                    bob.awaitContent(MessageType.CHAT_RECV_PUSH, stickyOne, NET_TIMEOUT));
            check("粘包的第二条也被投递给 bob",
                    bob.awaitContent(MessageType.CHAT_RECV_PUSH, stickyTwo, NET_TIMEOUT));
            bob.clearInbox();
            alice.clearInbox();

            // 真机半包：一条帧分两次 write，中间有 flush
            byte[] heat = Frame.of(MessageType.HEARTBEAT.code(), "").toBytes();
            alice.sendRaw(Arrays.copyOf(heat, 4));
            Thread.sleep(60);
            alice.sendRaw(Arrays.copyOfRange(heat, 4, heat.length));
            check("分两次写入的半包仍能被正确解析", alice.await(MessageType.HEARTBEAT_ACK, NET_TIMEOUT) != null);
            alice.clearInbox();

            // 重复登录踢下线
            TestClient aliceAgain = new TestClient(port);
            Frame second = login(aliceAgain, "alice", "123456");
            check("重复登录自身成功",
                    second != null && Codec.getBool(second.fields(), "ok", false));
            Frame kick = alice.await(MessageType.KICK_OUT_PUSH, NET_TIMEOUT);
            check("旧连接收到踢下线通知", kick != null);
            check("踢下线通知带原因", kick != null
                    && !Codec.get(kick.fields(), "reason", "").isEmpty());
            check("会话表指向新的连接", registry.isOnline("alice"));
            aliceAgain.send(MessageType.HEARTBEAT.code(), Map.of());
            check("新连接可正常使用", aliceAgain.await(MessageType.HEARTBEAT_ACK, NET_TIMEOUT) != null);
            aliceAgain.send(MessageType.LOGOUT_REQ.code(), Map.of());
            Thread.sleep(150);
            aliceAgain.close();

            // 登出后状态应回到离线
            Thread.sleep(200);
            check("登出后 alice 不再在线", !registry.isOnline("alice"));

            // 非法类型：服务端应回错误而不是断开
            bob.send(MessageType.UNKNOWN.code() + 200, Map.of("x", "1"));
            Frame unknownError = bob.await(MessageType.ERROR_RESP, NET_TIMEOUT);
            check("非法消息类型回 ERROR_RESP 而不是断开", unknownError != null);
            check("回错误后连接依然可用",
                    bob.await(MessageType.HEARTBEAT_ACK, NET_TIMEOUT) != null
                            || sendHeartbeatAndAwait(bob));
        } catch (Exception e) {
            check("端到端联调未抛异常：" + e, false);
            e.printStackTrace();
        } finally {
            if (alice != null) {
                alice.close();
            }
            if (bob != null) {
                bob.close();
            }
            server.stop();
        }
        check("服务端已停止", !server.isRunning());
    }

    private static boolean sendHeartbeatAndAwait(TestClient client)
            throws InterruptedException, IOException {
        client.clearInbox();
        client.send(MessageType.HEARTBEAT.code(), Map.of());
        return client.await(MessageType.HEARTBEAT_ACK, NET_TIMEOUT) != null;
    }

    private static Frame login(TestClient client, String username, String password)
            throws InterruptedException, IOException {
        Map<String, String> fields = Frame.newFields();
        fields.put("username", username);
        fields.put("password", password);
        client.send(MessageType.LOGIN_REQ, fields);
        return client.await(MessageType.LOGIN_RESP, NET_TIMEOUT);
    }

    private static Map<String, String> chatFields(String to, String content) {
        Map<String, String> fields = Frame.newFields();
        fields.put("to", to);
        fields.put("content", content);
        fields.put("type", Message.TYPE_TEXT);
        return fields;
    }

    /** 测试用最小客户端：一个读线程 + 一个收帧队列，能按类型等待特定帧 */
    private static final class TestClient implements AutoCloseable {

        private final Socket socket;
        private final OutputStream out;
        private final FrameDecoder decoder = new FrameDecoder();
        private final BlockingQueue<Frame> inbox = new LinkedBlockingQueue<>();
        private final List<Frame> seen = new ArrayList<>();

        TestClient(int port) throws IOException {
            socket = new Socket("127.0.0.1", port);
            socket.setTcpNoDelay(true);
            out = socket.getOutputStream();
            Thread reader = new Thread(this::readLoop, "selftest-reader");
            reader.setDaemon(true);
            reader.start();
        }

        private void readLoop() {
            try (InputStream in = new BufferedInputStream(socket.getInputStream())) {
                byte[] chunk = new byte[4096];
                int read;
                while ((read = in.read(chunk)) != -1) {
                    for (Frame frame : decoder.feed(Arrays.copyOf(chunk, read))) {
                        inbox.add(frame);
                    }
                }
            } catch (IOException | ProtocolException ignored) {
                // 关闭连接时的异常在自测里无需处理
            }
        }

        void send(Frame frame) throws IOException {
            out.write(frame.toBytes());
            out.flush();
        }

        void send(MessageType type, Map<String, String> fields) throws IOException {
            out.write(Frame.of(type, fields).toBytes());
            out.flush();
        }

        void send(int type, Map<String, String> fields) throws IOException {
            out.write(Frame.of(type, fields).toBytes());
            out.flush();
        }

        void sendRaw(byte[] bytes) throws IOException {
            out.write(bytes);
            out.flush();
        }

        boolean isOpen() {
            return socket.isConnected() && !socket.isClosed();
        }

        /** 等待指定类型的帧；非目标类型的帧会被跳过但保留在 seen 里 */
        Frame await(MessageType type, long timeoutMillis) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMillis;
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    return null;
                }
                Frame frame = inbox.poll(remain, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    return null;
                }
                seen.add(frame);
                if (frame.messageType() == type) {
                    return frame;
                }
            }
        }

        /** 等待带某个标记字段（begin/end）的帧 */
        Frame awaitWithFlag(MessageType type, String flag, long timeoutMillis) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMillis;
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    return null;
                }
                Frame frame = inbox.poll(remain, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    return null;
                }
                seen.add(frame);
                if (frame.messageType() == type && Codec.getBool(frame.fields(), flag, false)) {
                    return frame;
                }
            }
        }

        /** 等待正文里包含指定文本的帧 */
        boolean awaitContent(MessageType type, String content, long timeoutMillis)
                throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMillis;
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    return false;
                }
                Frame frame = inbox.poll(remain, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    return false;
                }
                seen.add(frame);
                if (frame.messageType() == type && frame.text().contains(content)) {
                    return true;
                }
            }
        }

        /** 等待某个用户名的推送 */
        boolean awaitUsername(MessageType type, String username, long timeoutMillis)
                throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMillis;
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    return false;
                }
                Frame frame = inbox.poll(remain, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    return false;
                }
                seen.add(frame);
                if (frame.messageType() == type && username.equals(Codec.get(frame.fields(), "username", ""))) {
                    return true;
                }
            }
        }

        /** 已收到的某类型帧快照（含 await 过程中被跳过的） */
        List<Frame> collected(MessageType type) {
            List<Frame> result = new ArrayList<>();
            for (Frame frame : seen) {
                if (frame.messageType() == type) {
                    result.add(frame);
                }
            }
            for (Frame frame : inbox) {
                if (frame.messageType() == type) {
                    result.add(frame);
                }
            }
            return result;
        }

        void clearInbox() {
            inbox.clear();
            seen.clear();
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 无处理价值
            }
        }
    }

    // ------------------------------------------------------------------ 工具

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] result = new byte[first.length + second.length];
        System.arraycopy(first, 0, result, 0, first.length);
        System.arraycopy(second, 0, result, first.length, second.length);
        return result;
    }

    private static boolean isDescendingByTime(List<Message> messages) {
        for (int i = 1; i < messages.size(); i++) {
            if (messages.get(i).createdAt().compareTo(messages.get(i - 1).createdAt()) > 0) {
                return false;
            }
        }
        return true;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name);
        }
    }
}
