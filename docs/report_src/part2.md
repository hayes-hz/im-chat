# 2  系统设计

## 2.1 架构模式

### 2.1.1 架构模式选择

系统采用「客户端 / 服务端」（C/S）结构，并在两端各做分层，整体形成「表现层 — 通信层 — 协议层 — 业务层 — 数据层 — 存储层」的六层结构。选择这一架构的理由是：

（1）协议与实体必须在两端共用。如果客户端与服务端各自维护一套「消息长什么样」的定义，一旦字段增加就会出现一边发得出、一边解不开的低级故障。因此把协议（Protocol、FrameDecoder）、编解码（Codec）、消息类型枚举（MessageType）和全部实体（Message、User、Friend、ChatGroup 等）收敛到独立的 common 包，两端编译同一份源码，从结构上杜绝不一致。

（2）网络与界面必须解耦。客户端严格按 MVC 组织：ChatClient 只负责收发字节，ClientState 作为模型集中保存登录用户、好友、群、会话记录与未读状态，各 Frame / Panel 只负责显示与事件，MainFrame 作为控制器接收网络帧、更新模型、再刷新视图。这样网络回调发生在读线程、界面刷新必须发生在事件分发线程的矛盾，被收敛到 MainFrame 一处统一处理。

（3）服务端「接入」与「业务」必须分离。ClientHandler 的职责只有「读字节 → 拆帧 → 交给分发器 → 统一清理」四件事，业务逻辑一行都不在里面，因此新增功能几乎不会改动它；全部业务集中在 RequestDispatcher，按账号、好友、单聊、群聊、文件、记录分节组织，入口只有 dispatch 一处。

（4）数据库访问必须可整体降级。系统的目标之一是在没有 MySQL 的机器上也能完整演示，因此把「有没有数据库」这件事完全局部化到数据访问层：DAO 每次操作先问一次 DatabaseManager 是否可用，不可用就转给 MemoryStore。上层的业务代码与界面完全不感知自己跑在哪种模式下。

### 2.1.2 架构图

<<FIG:fig2-1_系统架构图.png|图 2-1  系统架构图>>

各层职责如下：

（1）客户端表现层（client.view 包）：LoginFrame 负责登录窗（含连接与登录事件），MainFrame 负责主窗口、菜单、好友与群列表、会话标签页与状态栏，ChatPanel 负责单个会话的输入与渲染，GroupFrame 负责建群与群管理，HistoryFrame 负责记录查询，UITheme 统一字体与配色。本层不含任何字节级操作。

（2）客户端通信层（client.net 与 client.model 包）：ChatClient 维护一条到服务端的长连接，启动收帧线程与心跳定时器，发送时在 writeLock 上加锁保证一次 write 的原子性；ClientListener 是收帧回调接口；ClientState 是模型层，用并发容器保存全部共享状态；ConversationTarget 把「和谁聊」归一化为单聊或群聊。

（3）应用层协议层（common 包）：Protocol 定义 9 字节定长头（魔数 IMCH、类型码、正文长度）并提供编解码与校验；FrameDecoder 用累积缓冲区把字节流还原成完整帧，处理粘包与半包；Codec 实现 key=value 扁平文本编解码并转义特殊字符；MessageType 是 60 余个消息类型的枚举；其余 12 个类为端到端共用的实体与工具（含 Pager 分页计算、PasswordUtil 口令摘要、UserStatus 状态常量、FileNames 文件名清洗）。

（4）服务端接入与并发层（server.net 与 server.session 包）：ChatServer 绑定端口、用固定线程池承载连接、用调度器定期收割超时连接；ClientHandler 是每连接的处理线程；ClientSession 是服务端侧会话对象，内含出站队列与专属写线程；SessionRegistry 是在线会话表；FileTransferHandler 负责文件解码落盘。

（5）服务端业务层（server.handler 包）：RequestDispatcher 是服务端的「大脑」，把一条协议帧翻译成一次业务动作，内部持有在线会话表、五类 DAO、离线队列与文件处理器。

（6）数据访问层与存储层（server.db 与 db 包）：UserDao、FriendDao、GroupDao、MessageDao、FileDao 对应五类数据；MemoryStore 是内存兜底数据源；DatabaseManager 以「探测 + 降级」策略管理连接并提供 withConnection、inTransaction 两个模板方法；DbConfig 集中连接参数。存储层为 MySQL 8 的 imchat 库（7 张表）与本地文件目录 server_files、received_files。

## 2.2 功能结构设计

系统的功能结构如下图所示，分为账号与好友、即时会话、消息与记录、服务与数据四个模块。

<<FIG:fig2-2_系统功能结构图.png|图 2-2  系统功能结构图>>

（1）账号与好友模块：注册（用户名唯一校验，口令 SHA-256 摘要入库）、登录与注销、昵称与头像修改、在线/忙碌/隐身/离线状态切换、按用户名或昵称搜索用户、发送与处理好友申请、修改好友分组、删除好友。

（2）即时会话模块：单聊（实时消息、送达回执、已读通知）、群聊（建群、邀请与移出成员、群公告、群消息广播）、文件传输（图片与文件，服务端留存副本、接收端落盘）。

（3）消息与记录模块：消息先落库再投递、离线消息补投并标记已读、按会话分页加载聊天记录、按时间范围与关键字检索历史消息。

（4）服务与数据模块：心跳保活（客户端 20 秒一次）与服务端超时收割（90 秒阈值、30 秒扫描）、在线会话表维护、重复登录踢下线、数据库持久化与内存兜底降级。

## 2.3 类设计

### 2.3.1 类图

系统共 49 个类（不含工具程序），下图展示与「登录—会话—投递—落库」主链路直接相关的核心类及其关系。

<<FIG:fig2-3_系统类图.png|图 2-3  系统核心类图>>

### 2.3.2 类说明表

表 2-1  类说明表

| 类名 | 所属包 | 职责描述 |
| --- | --- | --- |
| Main | 默认包 | 程序入口：先在后台线程启动服务端（端口占用则退化为随机端口），再打开登录窗；支持 --server-only |
| Protocol | common | 9 字节定长头协议：魔数校验、类型码读取、正文长度读写、长度合法性校验与编码 |
| Frame | common | 一个完整协议帧（record），提供按类型、字符串、键值表三种构造方式与 fields() 解析 |
| FrameDecoder | common | 拆包状态机：累积缓冲区 + 循环取帧，处理粘包、半包与混合切分；错位即抛异常 |
| Codec | common | 扁平文本编解码：Map 与 key=value 互转，转义反斜杠、换行、等号与与号 |
| MessageType | common | 协议头类型码枚举（60 余项），未知类型统一映射为 UNKNOWN 而不抛异常 |
| Message | common | 消息实体（record），单聊群聊共表；含 conversationKey 会话键归一化方法 |
| User / Friend / ChatGroup / GroupMember / FriendRequest / FileTransfer | common | 其余实体（record），字段与数据表一一对应，提供 toFields/fromFields 与协议互转 |
| OfflineQueue | common | 离线消息队列：按用户分桶、内层加锁，容量上限 500 条，溢出丢弃最旧一条 |
| Pager | common | 分页纯函数：页码夹取、偏移量计算（long 防溢出）、总页数、本页条数与内存切页 |
| PasswordUtil / TimeUtil / FileNames / UserStatus / ProtocolException | common | 口令 SHA-256 摘要与弱口令校验、时间格式化与区间判断、文件名清洗与人类可读大小、状态常量、协议异常 |
| ChatServer | server.net | 服务端主循环：绑定端口、accept 独立线程、64 线程连接池、30 秒周期收割超时连接 |
| ClientHandler | server.net | 每连接处理线程：读字节 → 喂给 FrameDecoder → 交分发器；清理用 CAS 保证只执行一次 |
| ClientSession | server.net | 服务端侧会话：出站队列（上限 2000）+ 专属写线程，优雅关闭先排空队列再关 socket |
| SessionRegistry | server.session | 在线会话表：ConcurrentHashMap 维护用户名→会话、全部连接两张视图；负责踢下线与超时收割 |
| RequestDispatcher | server.handler | 业务分发器：把协议帧翻译成业务动作，统一异常兜底，是服务端唯一业务入口 |
| FileTransferHandler | server.net | 文件传输：Base64 解码、双重大小校验、文件名清洗、按接收方分目录落盘并登记记录 |
| MessageDao | server.db | 消息表 DAO：写入、会话分页、关键字与时间范围检索、未投递读取、已投递/已读标记 |
| UserDao / FriendDao / GroupDao | server.db | 用户、好友关系、群组与群成员的增删查改；全部使用 PreparedStatement |
| FileDao / DbUtil | server.db | 文件传输记录 DAO；DbUtil 负责 ResultSet 取值与空值兜底 |
| MemoryStore | server.db | 内存兜底数据源：与 schema.sql 一致的示例数据，方法级同步，无数据库时接管全部读写 |
| DatabaseManager / DbConfig | db | 连接单例：探测可用性、失败降级、withConnection 与 inTransaction 模板方法；DbConfig 集中连接参数 |
| ChatClient | client.net | 客户端长连接：收帧线程 + 心跳定时器 + 写锁，未连接时不排队而是交由上层提示 |
| ClientState / ConversationTarget | client.model | 客户端模型：登录用户、好友、群、会话记录与未读状态；会话目标的单聊/群聊归一化 |
| LoginFrame / RegisterDialog / SearchUserDialog | client.view | 登录窗（SwingWorker 避免连接阻塞界面）、注册对话框、用户搜索对话框 |
| MainFrame | client.view | 主窗口兼控制器：菜单、好友与群列表、会话标签页、状态栏；把服务端帧路由到各视图 |
| ChatPanel / ChatFrame / FriendListPanel / GroupFrame / HistoryFrame / UITheme | client.view | 会话面板（文本渲染、自动滚动、分页与文件发送）、独立会话窗、好友列表、群管理窗、记录查询窗与界面主题 |

## 2.4 关键流程设计

### 2.4.1 登录握手与会话建立

登录是系统最完整的一条链路，它同时完成了身份校验、会话注册、状态落库与三类推送：

（1）客户端在登录窗点击「登录」后，先由 SwingWorker 在后台线程建立连接（带 5 秒超时），避免阻塞界面；连接成功后发送 LOGIN_REQ，字段为 username、password、status、client、time。

（2）服务端 RequestDispatcher.handleLogin 依次做四步校验与处理：用户名与口令非空判断、按用户名查库、用 PasswordUtil.matches 比对 SHA-256 摘要、调用 SessionRegistry.attach 把会话绑定到用户名。

（3）attach 会返回被顶掉的旧会话（若存在），服务端向旧连接推送 KICK_OUT_PUSH 并调用 close 优雅关闭；随后更新 tb_user 的 status 与 last_login。

（4）服务端回 LOGIN_RESP（ok、nickname、avatar、status、serverTime），紧接着执行三个动作：推送该用户的待处理好友申请、补投离线消息、向全部好友推送该用户上线状态。

### 2.4.2 单聊消息收发与粘包重组

消息收发的完整流程如下图所示。它贯穿「客户端通信层 → 应用层协议 → 服务端业务层 → 数据层」四层，是系统的主链路。

<<FIG:fig2-4_消息收发流程图.png|图 2-4  消息收发流程图>>

流程说明：

（1）客户端在 writeLock 上同步，把「类型 + 长度 + 正文」编码后一次写入 Socket。加锁是必需的——界面线程与心跳线程都会写同一个 Socket，若两条消息的字节交错，接收方会解出「半条 A + 半条 B」。

（2）服务端 ClientHandler 读到一段字节后，用 Arrays.copyOf(chunk, read) 截出有效长度再喂给 FrameDecoder，绝不假设「一次 read 就是一帧」。

（3）FrameDecoder 把新数据追加到累积缓冲区尾部，然后循环判断：只要缓冲区里还有不少于 9 字节的头部，就读出正文长度；若剩余数据不足以凑满正文，说明是半包，原样保留等下次数据。每取出一帧就把剩余字节左移，因此「一次读到 1.6 条消息」会先吐出 1 条完整帧，再把那 0.6 条留在缓冲区。

（4）RequestDispatcher.handleChatSend 先构造 Message 并调用 MessageDao.insert 落库，拿到自增主键与规范化后的时间；这一步保证「离线时不丢消息」。

（5）查询接收方是否在线：在线则通过 SessionRegistry.sendTo 把 CHAT_RECV_PUSH 投递给对方的出站队列，成功入队后把该消息标记 is_delivered = 1；不在线则保留 is_delivered = 0，等待对方上线时由 loadUndelivered 取出补发（单次上限 200 条，防止积压账号在登录瞬间造成推送风暴）。

（6）无论是否送达，服务端都回 CHAT_SEND_RESP 给发送方，消息文案区分为「已送达」与「对方不在线，已保存为离线消息」。

### 2.4.3 文件传输

文件传输同样复用同一条协议链路：客户端把文件读成字节、Base64 编码后放入 FILE_SEND_REQ 的 data 字段。服务端做双重校验——先看客户端申报的 fileSize，再把 Base64 解码后按实际字节数复验一次，因为申报值不可信；两端上限均为 4MB（Base64 后约 5.4MB，仍在单帧 8MB 上限之内）。校验通过后清洗文件名（只保留文件名部分并过滤特殊字符，阻止 ../../ 路径穿越），按接收方分目录写入 server_files/to_<user>/，文件名前缀当前时间戳防覆盖，并登记一条 tb_file_transfer 记录。这是有意的取舍：课程场景下文件通常在几 MB 以内，单帧承载的实现与调试成本最低；若要做大文件，则应改为分块传输并引入断点续传校验，这一点已列入第 6 章的改进方向。

# 3  数据设计

## 3.1 数据模型说明

系统使用 MySQL 存储业务数据，数据库名 imchat，字符集 utf8mb4，共 7 张表：用户、好友关系、好友申请、群组、群成员、消息记录、文件传输记录。设计上有四点取舍需要说明：

（1）不使用外键约束。课程演示环境常出现「先删库再建库」的操作，外键会让删除顺序变得敏感；数据完整性改由服务端业务层保证（例如同意好友申请时在一个事务里同时写两条好友关系），索引照常建立。

（2）好友关系双向各存一条。查「我的好友」恒为 WHERE user_id = ?，单列条件能把索引吃满，不需要 OR 或 UNION；代价是建立关系时要写两行，由事务保证原子性。

（3）消息单聊群聊共表。两者字段 90% 重合，差异只在「收件人是某个人」还是「某个群」：单聊用 to_user 有效、group_id 为 0，群聊则相反。共表后历史查询可以用一条 SQL 拉出两个会话的全部记录，按时间排序即可还原真实聊天顺序。is_delivered 与 is_read 两个标记分别支撑离线补发与已读回执。

（4）口令只存 SHA-256 摘要，任何日志与应答都不回显口令；建库脚本预置 4 个演示账号（alice / bob / carol / david）、6 条好友关系、1 个示例群与 3 名成员、1 条待处理好友申请以及 8 条历史消息，保证两种数据模式下界面表现一致。

表 3-1  数据表结构表

| 表名 | 字段 | 类型 | 说明 |
| --- | --- | --- | --- |
| tb_user | id | BIGINT 自增主键 | 用户主键 |
| tb_user | username | VARCHAR(64) 唯一 | 登录名，全局唯一 |
| tb_user | password_hash | CHAR(64) | 口令的 SHA-256 十六进制摘要 |
| tb_user | nickname | VARCHAR(64) | 昵称，为空时界面回退显示用户名 |
| tb_user | avatar_path | VARCHAR(255) | 头像文件路径 |
| tb_user | status | VARCHAR(16) | ONLINE / BUSY / INVISIBLE / OFFLINE |
| tb_user | last_login | DATETIME | 最近一次登录时间 |
| tb_user | created_at | DATETIME | 注册时间，默认当前时间 |
| tb_friend | id | BIGINT 自增主键 | 关系主键 |
| tb_friend | user_id / friend_id | BIGINT | 拥有者与好友的用户 id，唯一键 (user_id, friend_id) |
| tb_friend | group_name | VARCHAR(32) | 好友分组名，默认「我的好友」 |
| tb_friend | created_at | DATETIME | 建立关系时间 |
| tb_friend_request | id | BIGINT 自增主键 | 申请主键 |
| tb_friend_request | from_user / to_user | VARCHAR(64) | 申请人与被申请人用户名 |
| tb_friend_request | message | VARCHAR(255) | 申请附言 |
| tb_friend_request | status | VARCHAR(16) | PENDING / ACCEPTED / REJECTED |
| tb_friend_request | created_at | DATETIME | 申请时间 |
| tb_chat_group | id | BIGINT 自增主键 | 群号 |
| tb_chat_group | name | VARCHAR(64) | 群名称 |
| tb_chat_group | owner_id | BIGINT | 群主用户 id |
| tb_chat_group | announcement | VARCHAR(500) | 群公告，最新一条覆盖旧值 |
| tb_chat_group | created_at | DATETIME | 建群时间 |
| tb_group_member | group_id / user_id | BIGINT 联合主键 | 群与成员，联合主键保证不重复入群 |
| tb_group_member | role | VARCHAR(16) | OWNER / MEMBER |
| tb_group_member | joined_at | DATETIME | 入群时间 |
| tb_message | id | BIGINT 自增主键 | 消息主键，同时作为同秒排序的第二排序键 |
| tb_message | from_user | VARCHAR(64) | 发送者用户名 |
| tb_message | to_user | VARCHAR(64) | 单聊接收者；群聊为空串 |
| tb_message | group_id | BIGINT | 群聊群号；单聊为 0 |
| tb_message | content | TEXT | 正文，图片或文件时存文件名与说明 |
| tb_message | msg_type | VARCHAR(16) | TEXT / IMAGE / FILE / SYSTEM |
| tb_message | is_delivered / is_read | TINYINT(1) | 是否已投递到在线客户端、是否已读 |
| tb_message | created_at | DATETIME | 发送时间 |
| tb_file_transfer | id | BIGINT 自增主键 | 传输记录主键 |
| tb_file_transfer | from_user / to_user | VARCHAR(64) | 发送者与接收者用户名 |
| tb_file_transfer | file_name | VARCHAR(255) | 清洗后的文件名 |
| tb_file_transfer | file_size | BIGINT | 文件字节数 |
| tb_file_transfer | saved_path | VARCHAR(500) | 服务端落盘绝对路径 |
| tb_file_transfer | created_at | DATETIME | 传输时间 |

表 3-2  索引设计表

| 表 | 索引 | 用途 |
| --- | --- | --- |
| tb_user | uk_user_username (username) | 登录与注册时的唯一性校验 |
| tb_friend | uk_friend_pair (user_id, friend_id)、idx_friend_user (user_id) | 防止重复加好友、加速「我的好友」查询 |
| tb_friend_request | idx_request_to (to_user, status)、idx_request_from (from_user, status) | 待处理申请查询、重复申请判定 |
| tb_group_member | 主键 (group_id, user_id)、idx_member_user (user_id) | 群成员查询与「我所在的群」查询 |
| tb_message | idx_message_pair (from_user, to_user, created_at) | 单聊会话分页按时间取页 |
| tb_message | idx_message_group (group_id, created_at) | 群聊记录分页 |
| tb_message | idx_message_undelivered (to_user, is_delivered) | 上线时快速捞出未投递消息 |

数据访问的统一模式是：DAO 不自行管理连接，而是调用 DatabaseManager 的 withConnection(action, fallback) 模板方法，连接不可用或执行异常时返回 fallback（空列表、false 等），因此数据库故障永远不会中断界面流程。分页一律使用 LIMIT ? OFFSET ?，偏移量由 Pager 计算并做越界与溢出保护；排序统一使用 created_at DESC, id DESC，用自增主键兜底解决「同一秒内多条消息在相邻两页间跳动」的问题。

## 3.2 状态转换图

客户端与服务端之间的一条连接会经历「未连接—已连接—已登录—离线」的完整生命周期，同时在线用户还可以在已登录状态下切换忙碌或隐身。这一状态机的转换条件与代码中的处理点一一对应，如下图所示。

<<FIG:fig3-1_连接状态转换图.png|图 3-1  连接状态转换图>>

状态说明：

（1）未连接：登录窗刚打开、尚未建立 TCP 连接。用户点击登录后，SwingWorker 在后台线程发起 connect()，成功后进入已连接。

（2）已连接（未登录）：TCP 已建立但尚未通过身份校验。会话被登记进 SessionRegistry 的全部连接视图，但不在「用户名 → 会话」的映射里；如果这条连接始终不发登录包，会由超时收割逻辑回收，避免资源泄漏。

（3）已登录（在线）：LOGIN_REQ 校验通过后，SessionRegistry.attach 把会话绑定到用户名，数据库中的 status 置为 ONLINE，并向好友推送上线状态。

（4）忙碌 / 隐身：用户在主界面状态下拉框切换后发送 STATUS_REQ，服务端更新状态并推送给好友；隐身仅对好友不可见，连接与消息能力完全不变。

（5）心跳超时或对端断开：客户端每 20 秒发送一次 HEARTBEAT，服务端刷新最近活跃时间；若 90 秒内没有任何数据，ChatServer 的调度器会调用 SessionRegistry.sweepIdle 主动收割。这一步针对的是「客户端崩溃、网线被拔、进程被强杀」这类不发送 TCP FIN 的半开连接——只靠心跳无法证明对端还活着，必须由服务端按活跃时间主动清理。

（6）离线（会话结束）：登出、被踢下线或超时清理后，会话从两张视图中摘除，数据库状态置为 OFFLINE，并向好友推送离线状态。被踢下线的旧连接会先收到 KICK_OUT_PUSH 再关闭——由于发送是异步入队，关闭前必须先让写线程把通知写完，否则用户会表现为「莫名其妙掉线且没有任何提示」。

<<PAGEBREAK>>
