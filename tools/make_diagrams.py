# -*- coding: utf-8 -*-
"""
生成《即时通讯系统》课程设计报告的全部插图。

依赖同目录下的 diagram_lib.py（Pillow 实现）。
运行：D:\\System\\Python314\\python.exe tools/make_diagrams.py

输出到 docs/images/：
    fig1-1_系统用例图.png
    fig2-1_系统架构图.png
    fig2-2_系统功能结构图.png
    fig2-3_系统类图.png
    fig2-4_消息收发流程图.png
    fig3-1_连接状态转换图.png

图中出现的类名、包名、端口、表名全部与 IMChat/src 下的真实代码一致。
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import diagram_lib as D

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(BASE, "docs", "images")


def fig_use_case():
    D.build_use_case(os.path.join(OUT, "fig1-1_系统用例图.png"), {
        "title": "即时通讯系统用例图",
        "system": "即时通讯系统（客户端 + 服务端）",
        "actors": ["普通用户"],
        "cases": [
            "注册账号",
            "登录 / 注销",
            "维护资料与在线状态",
            "搜索用户并添加好友",
            "处理好友申请",
            "发送 / 接收单聊消息",
            "创建群并邀请成员",
            "收发群消息",
            "发送 / 接收文件",
            "查询聊天记录",
            "接收离线消息",
            "心跳保活与状态推送",
        ],
    })


def fig_architecture():
    D.build_architecture(os.path.join(OUT, "fig2-1_系统架构图.png"), {
        "title": "即时通讯系统分层架构图",
        "layers": [
            {"name": "客户端表现层（client.view）",
             "color": "#D6E6F7",
             "items": ["LoginFrame 登录窗", "MainFrame 主窗口", "ChatPanel 会话面板",
                       "GroupFrame 群管理", "HistoryFrame 记录查询"]},
            {"name": "客户端通信层（client.net / client.model）",
             "color": "#E3F0DA",
             "items": ["ChatClient", "ClientListener", "ClientState", "ConversationTarget"]},
            {"name": "应用层协议（common，端到端共用）",
             "color": "#FCEFD6",
             "items": ["Protocol 定长头", "FrameDecoder 拆包", "Frame / Codec",
                       "MessageType 枚举", "12 个实体类"]},
            {"name": "服务端接入与并发层（server.net / session）",
             "color": "#E1E9F5",
             "items": ["ChatServer", "ClientHandler", "ClientSession",
                       "SessionRegistry", "FileTransferHandler"]},
            {"name": "服务端业务层（server.handler）",
             "color": "#F3E1EC",
             "items": ["RequestDispatcher 业务分发（账号 / 好友 / 单聊 / 群聊 / 文件 / 记录）"]},
            {"name": "数据访问层（server.db / db）",
             "color": "#E8E4F3",
             "items": ["UserDao / FriendDao", "GroupDao / MessageDao", "FileDao / MemoryStore",
                       "DatabaseManager", "DbConfig"]},
            {"name": "存储层",
             "color": "#EAF2FB",
             "items": ["MySQL 8 · imchat（7 张表）", "文件系统 server_files", "接收目录 received_files"]},
        ],
    })


def fig_function_tree():
    D.build_function_tree(os.path.join(OUT, "fig2-2_系统功能结构图.png"), {
        "title": "即时通讯系统功能结构图",
        "root": "即时通讯系统",
        "groups": [
            {"name": "账号与好友", "leaves": ["注册 / 登录 / 注销", "搜索与好友申请"]},
            {"name": "即时会话", "leaves": ["单聊 / 群聊会话", "文件传输"]},
            {"name": "消息与记录", "leaves": ["离线消息补投", "分页与关键字检索"]},
            {"name": "服务与数据", "leaves": ["心跳保活与踢下线", "数据库 / 内存降级"]},
        ],
    })


def fig_class_diagram():
    cls = [
        {"name": "Protocol", "stereo": "final class",
         "fields": ["+ MAGIC = \"IMCH\"", "+ HEADER_LENGTH = 9", "+ MAX_BODY_LENGTH = 8MB"],
         "methods": ["+ encode(type, body)", "+ readBodyLength()", "+ isCorrupted()"]},
        {"name": "Frame", "stereo": "record",
         "fields": ["- type : int", "- body : byte[]"],
         "methods": ["+ of(type, fields)", "+ fields()", "+ toBytes()"]},
        {"name": "FrameDecoder", "stereo": "final class",
         "fields": ["- buffer : byte[]", "- size : int", "- decodedFrames : long"],
         "methods": ["+ feed(chunk)", "+ drain()", "+ hasPartialFrame()"]},
        {"name": "Codec", "stereo": "final class",
         "fields": ["- ESCAPE = '\\\\'"],
         "methods": ["+ encode(fields)", "+ decode(text)", "+ escape()/unescape()"]},

        {"name": "MessageType", "stereo": "enum",
         "fields": ["LOGIN_REQ=1 ... HISTORY_RESP=81"],
         "methods": ["+ code()", "+ fromCode(int)"]},
        {"name": "Message", "stereo": "record",
         "fields": ["id / fromUser / toUser", "groupId / content / msgType",
                    "delivered / read / createdAt"],
         "methods": ["+ TYPE_TEXT / TYPE_FILE", "+ toFields()", "+ fromFields()"]},
        {"name": "OfflineQueue", "stereo": "final class",
         "fields": ["- queues : ConcurrentHashMap", "- maxPerUser : int"],
         "methods": ["+ enqueue(user, frame)", "+ drain(user)"]},
        {"name": "Pager", "stereo": "final class",
         "fields": ["+ DEFAULT_PAGE_SIZE = 20"],
         "methods": ["+ offset(page, size)", "+ totalPages(total, size)", "+ slice(list, ...)"]},

        {"name": "ChatServer", "stereo": "final class",
         "fields": ["+ DEFAULT_PORT = 9527", "- connectionPool : ExecutorService",
                    "- registry : SessionRegistry"],
         "methods": ["+ start()", "+ stop()", "- acceptLoop()"]},
        {"name": "ClientHandler", "stereo": "final class",
         "fields": ["implements Runnable", "- socket : Socket", "- session : ClientSession"],
         "methods": ["+ run()", "- cleanup()"]},
        {"name": "ClientSession", "stereo": "final class",
         "fields": ["- outbox : LinkedBlockingQueue", "- username : volatile String"],
         "methods": ["+ send(frame)", "+ close()", "+ idleMillis()"]},
        {"name": "SessionRegistry", "stereo": "final class",
         "fields": ["- byUsername : ConcurrentHashMap", "- allSessions : KeySet"],
         "methods": ["+ attach(username, s)", "+ sendTo(username, f)", "+ sweepIdle(ms)"]},

        {"name": "RequestDispatcher", "stereo": "final class",
         "fields": ["- registry : SessionRegistry", "- 5 个 DAO / OfflineQueue"],
         "methods": ["+ dispatch(session, frame)", "- handleLogin()", "- handleChatSend()"]},
        {"name": "MessageDao", "stereo": "final class",
         "fields": ["- db : DatabaseManager", "- memory : MemoryStore"],
         "methods": ["+ insert(msg)", "+ loadConversation()", "+ search()", "+ markAllRead()"]},
        {"name": "UserDao", "stereo": "final class",
         "fields": ["- db : DatabaseManager", "- memory : MemoryStore"],
         "methods": ["+ findByUsername()", "+ insert()", "+ updateStatus()"]},
        {"name": "MemoryStore", "stereo": "final class 单例",
         "fields": ["- users / friends / groups", "- messages（全表扫描）"],
         "methods": ["+ insertMessage()", "+ conversation()", "+ markAllRead()"]},

        {"name": "DatabaseManager", "stereo": "final class 单例",
         "fields": ["- available : boolean", "- lastError : String"],
         "methods": ["+ initialize()", "+ withConnection(a, fb)", "+ inTransaction()"]},
        {"name": "ChatClient", "stereo": "final class",
         "fields": ["- writeLock : Object", "- heartbeatScheduler", "- listener 列表"],
         "methods": ["+ connect(host, port)", "+ send(frame)", "+ close()"]},
        {"name": "MainFrame", "stereo": "final class extends JFrame",
         "fields": ["- state : ClientState", "- conversationTabs : JTabbedPane"],
         "methods": ["+ onFrame(frame)", "- handleIncoming()", "- openConversation()"]},
        {"name": "ChatPanel", "stereo": "final class extends JPanel",
         "fields": ["- target : ConversationTarget", "- history : List<Message>"],
         "methods": ["+ send()", "+ onIncomingMessage()", "+ loadLatestPage()"]},
    ]
    relations = [
        {"from": "FrameDecoder", "to": "Protocol", "label": "读头部"},
        {"from": "ClientHandler", "to": "ClientSession", "label": "持有"},
        {"from": "SessionRegistry", "to": "ClientSession", "label": "维护"},
        {"from": "RequestDispatcher", "to": "MessageDao", "label": "落库"},
        {"from": "MessageDao", "to": "MemoryStore", "label": "无库降级"},
        {"from": "UserDao", "to": "MemoryStore", "label": "无库降级"},
        {"from": "MainFrame", "to": "ChatClient", "label": "收发帧"},
    ]
    D.build_class_diagram(os.path.join(OUT, "fig2-3_系统类图.png"), {
        "title": "即时通讯系统核心类图",
        "classes": cls,
        "relations": relations,
    })


def fig_flow():
    D.build_flow(os.path.join(OUT, "fig2-4_消息收发流程图.png"), {
        "title": "单聊消息收发流程图",
        "width": 1000,
        "nodes": [
            {"id": "s", "text": "发送方点击「发送」", "type": "start", "x": 210, "y": 96, "w": 340},
            {"id": "a", "text": "ChatClient 加锁写入 Socket（类型 + 长度 + 正文）",
             "x": 180, "y": 176, "w": 400},
            {"id": "b", "text": "服务端 ClientHandler 把字节灌入 FrameDecoder",
             "x": 180, "y": 258, "w": 400},
            {"id": "c", "text": "取出一帧后交由 RequestDispatcher 按类型分发",
             "x": 180, "y": 340, "w": 400},
            {"id": "d", "text": "消息先落库 tb_message（is_delivered = 0）",
             "x": 180, "y": 422, "w": 400},
            {"id": "e", "text": "接收方当前是否在线？", "type": "cond",
             "x": 180, "y": 504, "w": 400},
            {"id": "g", "text": "推送 CHAT_RECV_PUSH 并标记已投递",
             "x": 180, "y": 596, "w": 400},
            {"id": "i", "text": "回执 CHAT_SEND_RESP 给发送方（已送达 / 离线）",
             "x": 180, "y": 678, "w": 400},
            {"id": "j", "text": "结束", "type": "end", "x": 210, "y": 760, "w": 340},
            {"id": "f", "text": "保留 is_delivered = 0，对方上线时补发",
             "type": "cond", "x": 660, "y": 504, "w": 300},
        ],
        "edges": [
            {"from": "s", "to": "a"},
            {"from": "a", "to": "b"},
            {"from": "b", "to": "c"},
            {"from": "c", "to": "d"},
            {"from": "d", "to": "e"},
            {"from": "e", "to": "g", "label": "在线"},
            {"from": "e", "to": "f", "label": "离线"},
            {"from": "g", "to": "i"},
            {"from": "f", "to": "i"},
            {"from": "i", "to": "j"},
        ],
    })


def fig_state():
    # 状态图用 build_flow 的胶囊节点绘制（全部取 start/end 形状），
    # 以获得完全可控的走线，避免交叉线穿过状态框。
    D.build_flow(os.path.join(OUT, "fig3-1_连接状态转换图.png"), {
        "title": "连接会话状态转换图",
        "width": 1000,
        "nodes": [
            {"id": "s0", "text": "未连接", "type": "end", "x": 150, "y": 100, "w": 260},
            {"id": "s1", "text": "已连接（未登录）", "type": "end", "x": 150, "y": 210, "w": 260},
            {"id": "s2", "text": "已登录（在线）", "type": "end", "x": 150, "y": 320, "w": 260},
            {"id": "s3", "text": "忙碌 / 隐身", "type": "end", "x": 620, "y": 320, "w": 260},
            {"id": "s4", "text": "心跳超时或对端断开", "type": "end", "x": 620, "y": 430, "w": 280},
            {"id": "s5", "text": "离线（会话结束）", "type": "end", "x": 150, "y": 560, "w": 260},
        ],
        "edges": [
            {"from": "s0", "to": "s1", "label": "connect() 建立连接"},
            {"from": "s1", "to": "s2", "label": "LOGIN_REQ 校验通过"},
            {"from": "s2", "to": "s3", "label": "STATUS_REQ 切换（可切回）"},
            {"from": "s2", "to": "s4", "label": "90 秒无心跳"},
            {"from": "s4", "to": "s5", "label": "服务端 sweepIdle 清理"},
            {"from": "s2", "to": "s5", "label": "LOGOUT_REQ / 被顶下线"},
        ],
    })


def main():
    os.makedirs(OUT, exist_ok=True)
    fig_use_case()
    fig_architecture()
    fig_function_tree()
    fig_class_diagram()
    fig_flow()
    fig_state()
    print("全部插图已生成到：" + OUT)


if __name__ == "__main__":
    main()
