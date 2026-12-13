# 4  系统实现

## 4.1 开发环境

表 4-1  开发环境表

| 类别 | 配置 |
| --- | --- |
| 操作系统 | Windows 10 / 11 |
| 开发语言 | Java 21（编译参数 `--release 21 -encoding UTF-8`） |
| 客户端界面 | Java Swing（系统默认外观 + 自定义 UITheme） |
| 网络通信 | java.net.Socket 长连接 + 自研「类型 + 长度 + 正文」定长头协议 |
| 并发模型 | java.util.concurrent：固定线程池、出站阻塞队列、ConcurrentHashMap、ScheduledExecutorService |
| 数据库 | MySQL 8.x（本机 8.4.10，端口 3306，库名 imchat，utf8mb4） |
| 数据库驱动 | mysql-connector-j 8.x（随项目附带于 lib/，编译期不 import，运行时反射加载） |
| 构建工具 | JDK 自带 javac / jar，build.bat 一键编译并打包 |
| 版本管理 | 本地目录管理（未引入 Maven / Gradle） |

## 4.2 项目结构

```
即时通讯系统/
├─ IMChat/src/
│  ├─ Main.java                  程序入口（先起服务端线程，再开登录窗）
│  ├─ common/                    两端共用：Protocol、FrameDecoder、Codec、Frame、MessageType
│  │                             与 Message/User/Friend/ChatGroup/GroupMember/
│  │                             FriendRequest/FileTransfer/OfflineQueue/Pager/
│  │                             PasswordUtil/TimeUtil/UserStatus/FileNames/ProtocolException
│  ├─ server/
│  │  ├─ net/                    ChatServer、ClientHandler、FileTransferHandler
│  │  ├─ session/                ClientSession、SessionRegistry
│  │  ├─ handler/                RequestDispatcher（业务分发）
│  │  └─ db/                     五个 DAO、MemoryStore、DbUtil
│  ├─ client/
│  │  ├─ net/                    ChatClient、ClientListener
│  │  ├─ model/                  ClientState、ConversationTarget
│  │  └─ view/                   LoginFrame、RegisterDialog、MainFrame、ChatPanel、
│  │                             ChatFrame、FriendListPanel、GroupFrame、
│  │                             HistoryFrame、SearchUserDialog、UITheme
│  └─ db/                        DatabaseManager、DbConfig
├─ lib/                          mysql-connector-j 驱动
├─ sql/schema.sql                建库建表脚本（含 4 个演示账号与示例数据）
├─ tools/                        SelfTest（305 条断言）、SmokeUi、diagram_lib.py、
│                                make_diagrams.py、ReportShot
├─ docs/                         报告正文（report_src/）与插图、运行截图（images/）
├─ build.bat / run.bat / run_tests.bat
├─ manifest.txt
└─ generate_report.py            本报告的生成脚本
```

## 4.3 核心代码

### 4.3.1 拆包状态机：粘包与半包重组

网络层最容易写错的地方就在这里。TCP 只保证字节有序，一次 read 的返回值与「一条消息」毫无对应关系：可能读到两条消息（粘包），也可能只读到半条（半包），甚至是「1.6 条」这种混合情况。实现的关键是引入累积缓冲区，并且每取出一帧就把剩余字节左移，而不是一次 read 只解一帧。缓冲区没有用 ByteArrayOutputStream，是因为它无法在不复制的前提下丢弃前缀；这里用一个可扩容的 byte[] 加下标，长连接下复用同一个数组，不会持续增长。

```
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
            throw new ProtocolException("正文长度字段非法：" + bodyLength);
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
```

出错时的处理同样重要：魔数不匹配说明流已经错位，此时任何「尽力恢复」的猜测都可能把后面的正文当成头部，越猜越乱，因此直接抛 ProtocolException 让上层断开重连。自测中专门覆盖了「两条消息挤在一个数组」「拆在头部中间」「拆在正文中间」三类切分，以及魔数错位、长度为负、长度超上限三种非法输入。

### 4.3.2 在线会话表与超时收割

会话表维护两张视图：byUsername 用于「消息投递给谁」「是否在线」，allSessions 保存全部活跃连接（含尚未登录的）。之所以必须保留后者，是因为刚连上却一直不发登录包的连接也要能被超时清理，否则就是一个典型的资源泄漏入口。踢下线的实现要点在于「条件删除」——旧连接后续的清理调用 remove(username, session) 时，如果当前记录已经是新会话，删除会失败，因此不会误删刚刚上线的新连接。

```
/** 绑定用户名并返回被顶掉的旧会话 */
public ClientSession attach(String username, ClientSession session) {
    if (username == null || username.isEmpty() || session == null) {
        return null;
    }
    allSessions.add(session);
    ClientSession previous = byUsername.put(username, session);
    session.bindUser(username);
    return previous;
}

/** 条件解绑：只有当前记录仍是该会话时才移除，避免误删新会话 */
public boolean detach(ClientSession session) {
    if (session == null) {
        return false;
    }
    String username = session.username();
    if (username == null || username.isEmpty()) {
        return false;
    }
    return byUsername.remove(username, session);
}

/** 给某个用户投递一帧；返回 false 表示离线，调用方据此决定是否存离线消息 */
public boolean sendTo(String username, Frame frame) {
    ClientSession session = get(username);
    if (session == null) {
        return false;
    }
    return session.send(frame);
}

/** 清理心跳超时的连接（客户端崩溃、拔网线都不会发 TCP FIN，只能由服务端主动收割） */
public int sweepIdle(long timeoutMillis) {
    int swept = 0;
    for (ClientSession session : connections()) {
        if (session.isClosed() || session.idleMillis() > timeoutMillis) {
            if (session.isLoggedIn()) {
                session.send(MessageType.ERROR_RESP, Map.of("error", "心跳超时，连接已关闭"));
            }
            session.setStatus(UserStatus.OFFLINE);
            session.close();
            remove(session);
            swept++;
        }
    }
    return swept;
}
```

每条连接配一个出站队列与专属写线程，是本系统最关键的并发取舍。如果业务线程直接往 Socket 写，多个线程给同一个人发消息时就必须加锁，一旦某个客户端网络卡住，持锁的写会阻塞所有人；改成「出站队列 + 单写线程」后，业务线程只做入队（几乎无等待），由写线程顺序取出写出。队列有界（2000 帧），满了就丢弃最旧的一帧——宁可让一个已经卡死的客户端丢消息，也不能让它把整个服务端的内存拖垮。

### 4.3.3 消息持久化与离线补投

消息采用「先落库、再投递」的顺序：先 insert 拿到自增主键与规范化时间，再查询对方是否在线。在线则推送并标记已投递；不在线则保留 is_delivered = 0，等对方上线时补发。分页查询统一按「新→旧」返回（界面显示最新一页最自然），并由 Pager 负责偏移量计算，避免 SQL 里出现负 OFFSET。

```
/** 单聊会话分页：返回最新的一页，按「新→旧」排列 */
public List<Message> loadConversation(String userA, String userB, int page, int pageSize) {
    if (!db.isAvailable()) {
        return memory.conversation(userA, userB, page, pageSize);
    }
    List<Message> result = db.withConnection(connection -> {
        List<Message> messages = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT """ + COLUMNS + """
                FROM tb_message
                WHERE group_id = 0
                  AND ((from_user = ? AND to_user = ?) OR (from_user = ? AND to_user = ?))
                ORDER BY created_at DESC, id DESC
                LIMIT ? OFFSET ?
                """)) {
            statement.setString(1, userA);
            statement.setString(2, userB);
            statement.setString(3, userB);
            statement.setString(4, userA);
            statement.setInt(5, Pager.normalizePageSize(pageSize));
            statement.setInt(6, Pager.offset(page, pageSize));
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    messages.add(read(rs));
                }
            }
        }
        return messages;
    }, new ArrayList<>());
    return result == null ? new ArrayList<>() : result;
}

/** 取出该用户全部「未投递」的私聊消息（上线补发用），单次上限 200 条 */
public List<Message> loadUndelivered(String username) {
    if (!db.isAvailable()) {
        return memory.undeliveredFor(username);
    }
    List<Message> result = db.withConnection(connection -> {
        List<Message> messages = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT """ + COLUMNS + """
                FROM tb_message
                WHERE group_id = 0 AND to_user = ? AND is_delivered = 0
                ORDER BY created_at, id
                LIMIT 200
                """)) {
            statement.setString(1, username);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    messages.add(read(rs));
                }
            }
        }
        return messages;
    }, new ArrayList<>());
    return result == null ? new ArrayList<>() : result;
}
```

排序里多加的 id DESC 不是可有可无的：created_at 精度是秒，同一秒内可能有多条消息，只按时间排序时它们的相对顺序由存储引擎决定，翻页时会出现「同一秒的消息在相邻两页间跳动或重复」，加上自增主键作为第二排序键后顺序才完全确定。补发加 200 条上限，则是为了避免一个积压很久的账号在登录瞬间造成一大波推送。

## 4.4 编译与运行

### 4.4.1 编译步骤

```
1) 建库建表（可选，未建库则运行于内存兜底模式）
   mysql -u root -p --default-character-set=utf8mb4 < sql/schema.sql
2) 双击 build.bat（或手工执行）
   javac --release 21 -encoding UTF-8 -cp "lib/*" -d IMChat/out/production/IMChat <全部源文件>
   jar --create --file 即时通讯系统.jar --manifest manifest.txt -C IMChat/out/production/IMChat .
3) 双击 run.bat 启动程序（一个进程内同时启动服务端与登录窗，端口 9527）
4) 双击 run_tests.bat 运行 305 条逻辑自测（协议编解码、粘包/半包、离线队列与端到端联调）
```

程序启动后会先在后台线程绑定 9527 端口（被占用时退化为系统分配的空闲端口），随后弹出登录窗。登录窗提供用户名、口令、服务器地址选择（内置 127.0.0.1:9527 等预设）、记住用户名勾选以及在线 / 隐身单选，口令以圆点回显；连接操作放在 SwingWorker 中执行，因此即使服务端不可达，5 秒超时提示出现前界面也不会假死。内置演示账号为 alice / bob / carol / david，口令均为 123456。

### 4.4.2 运行效果

程序启动后首先显示登录窗，用户名默认填充 alice，服务器地址默认 127.0.0.1:9527。

<<FIG:fig4-1_登录窗口.png|图 4-1  登录窗口>>

登录成功后进入主界面：左侧是好友列表（按分组展示，本次演示为 2 位好友）与「我的群」列表（1 个群、3 名成员），右侧是会话标签页区域，底部状态栏显示当前用户、我的状态切换下拉框、连接状态与最近一条操作反馈。

<<FIG:fig4-2_主界面.png|图 4-2  主聊天界面>>

打开某个好友的会话后进入会话窗口：上方显示对方昵称与「私聊会话」子标题，中间是聊天记录区（按日期分段，自己的消息带「我」前缀），底部是消息类型下拉框、自动滚动、回车发送等选项以及「加载更早 / 发送文件 / 发送」三个按钮。下图为与卡罗尔的会话窗口，其中的消息是通过真实 Socket 协议实时收发并落库后加载出来的。

<<FIG:fig4-3_单聊会话窗口.png|图 4-3  单聊会话窗口>>

## 4.5 关键技术点

表 4-2  关键技术点表

| 技术点 | 所在位置 | 说明 |
| --- | --- | --- |
| 自研定长头协议 | common/Protocol | 4 字节魔数 + 1 字节类型码 + 4 字节正文长度，共 9 字节；正文用标准 UTF-8，无 64KB 长度上限 |
| 累积缓冲区拆包 | common/FrameDecoder | 循环取帧 + 剩余字节左移，一次 feed 可吐出 0 到 N 个完整帧；错位即抛异常 |
| 扁平文本编解码 | common/Codec | key=value 以 & 连接，转义反斜杠、换行、等号与与号，抓包肉眼可读 |
| 有界连接线程池 | server/net/ChatServer | 固定 64 线程承载并发连接；accept 单独一个线程，避免与业务处理争用导致无法接受新连接 |
| 出站队列 + 单写线程 | server/session/ClientSession | 业务线程只入队，慢客户端不阻塞他人；队列满丢最旧一帧并计数 |
| 并发在线会话表 | server/session/SessionRegistry | ConcurrentHashMap 双视图；条件删除实现「重复登录踢下线」不误删新会话 |
| 心跳保活与超时收割 | ChatServer + SessionRegistry | 客户端 20 秒心跳、服务端 90 秒阈值、30 秒周期收割，专治半开连接 |
| 先落库再投递 | server/handler/RequestDispatcher | 保证离线不丢消息；在线投递后置 is_delivered = 1 |
| 离线消息补投 | MessageDao.loadUndelivered | 上线时按时间顺序补发并标记已读，单次上限 200 条 |
| 索引与分页兜底排序 | server/db/MessageDao | 三条组合索引支撑会话与未投递查询；created_at DESC, id DESC 消除同秒翻页抖动 |
| 探测式数据库降级 | db/DatabaseManager + server/db/MemoryStore | withConnection 模板方法 + 内存兜底，无数据库模式为正常路径 |
| 事务保证好友关系原子性 | db/DatabaseManager.inTransaction | 同意好友申请时两条关系同时写入或同时回滚 |
| 文件传输安全处理 | server/net/FileTransferHandler | Base64 双重大小校验 + 文件名清洗防路径穿越 + 时间戳前缀防覆盖 |
| Swing 线程纪律 | client/view/MainFrame | 网络帧在读线程到达，统一经 invokeLater 切回事件分发线程刷新界面 |
| 界面不阻塞的连接 | client/view/LoginFrame | SwingWorker 在后台执行带 5 秒超时的 connect，超时不再让界面假死 |

<<PAGEBREAK>>
