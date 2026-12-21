# 即时通讯系统

[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](https://github.com/the-shop/mitnc/blob/main/LICENSE)

> Java 程序课程设计（2026-2027-1）
> Socket 长连接 · 单聊群聊 · 离线消息 · 消息持久化

## 一、项目简介

对标企业级开源 IM 服务器 Openfire 的核心链路，实现一套可自建的即时通讯系统：
客户端与服务端通过 Socket 长连接通信，服务端管理用户会话、转发消息并落库，支持单聊、群聊与离线消息补发。

## 二、技术栈

| 类别 | 技术选型 | 说明 |
|---|---|---|
| 开发语言 | **Java 21**（JDK 21 或更新） | 使用 record、文本块、switch 表达式 |
| 网络通信 | **Socket + 自研文本协议** | 服务端用线程池处理连接，客户端长连接收发 |
| 客户端界面 | **Java Swing** | 登录窗口、好友列表、会话窗口、群聊窗口 |
| 并发模型 | `java.util.concurrent` | 连接线程池、消息队列、在线会话表（ConcurrentHashMap） |
| 传输格式 | 自研定长头 + 正文协议 | 类型、长度、正文三段式，解决粘包/半包问题 |
| 数据库 | **MySQL 8.0** | 用户、好友关系、群组、消息记录、离线消息 |
| 数据访问 | **JDBC**（mysql-connector-j 8.x） | 手写 DAO，消息批量写入 + 分页查询 |
| 文件传输 | Socket 二进制分块传输 | 支持头像与聊天文件 |
| 构建打包 | `javac` + `jar`（`build.bat` 一键脚本） | 不依赖 Maven / Gradle |
| 运行环境 | Windows + JDK 21 + MySQL 8.0 | 服务端先启动，客户端可开多个实例互聊 |

## 三、功能模块

| 分类 | 功能 |
|---|---|
| 用户 | 注册、登录、修改昵称与头像、在线/离线状态 |
| 好友 | 搜索用户、发送好友申请、同意/拒绝、好友分组、删除好友 |
| 单聊 | 一对一实时消息、消息回执、聊天记录分页加载 |
| 群聊 | 创建群、邀请/移除成员、群消息广播、群公告 |
| 离线消息 | 用户不在线时消息入库，上线后自动补发并标记已读 |
| 会话管理 | 在线会话表维护、重复登录踢下线、心跳保活与超时清理 |
| 文件传输 | 发送图片与文件、接收端保存到本地目录 |
| 记录查询 | 按会话与时间范围查询历史消息、关键字检索 |

## 四、数据库设计

数据库名：`imchat`，字符集 `utf8mb4`。

| 表名 | 字段要点 | 用途 |
|---|---|---|
| `tb_user` | id, username, password_hash, nickname, avatar_path, status, last_login, created_at | 用户与在线状态 |
| `tb_friend` | id, user_id, friend_id, group_name, created_at | 好友关系（双向各存一条） |
| `tb_friend_request` | id, from_user, to_user, message, status, created_at | 好友申请 |
| `tb_chat_group` | id, name, owner_id, announcement, created_at | 群组 |
| `tb_group_member` | group_id, user_id, role, joined_at | 群成员 |
| `tb_message` | id, from_user, to_user, group_id, content, msg_type, is_delivered, is_read, created_at | 消息记录（单聊 to_user 有效，群聊 group_id 有效） |
| `tb_file_transfer` | id, from_user, to_user, file_name, file_size, saved_path, created_at | 文件传输记录 |

> 索引：`tb_message(from_user, to_user, created_at)`、`tb_message(group_id, created_at)`，保证会话记录分页查询效率。

## 五、目录结构

```
即时通讯系统/
  IMChat/
    server/src/
      ServerMain.java            # 服务端入口
      net/                       # 监听、连接线程池、协议编解码、心跳
      handler/                   # 登录/好友/消息/群组 业务处理
      db/                        # 连接管理、DAO、离线消息队列
    client/src/
      ClientMain.java            # 客户端入口
      net/                       # 连接、收发线程、协议编解码
      view/                      # 登录窗、主窗口、会话窗、群聊窗
    common/src/                  # 双方共用的协议常量与消息实体
  lib/                           # mysql-connector-j 驱动
  sql/schema.sql                 # 建库建表脚本
  tools/                         # SelfTest / DiagramTool / ShotTool
  docs/images/                   # 报告插图与运行截图
  build.bat / run.bat / run_tests.bat / diagram.bat / shot.bat
```

## 六、运行方式

```
1) 执行 sql/schema.sql 建库建表
2) 修改 server/src/db/DbConfig.java 中的连接地址、用户名、密码
3) build.bat        编译并打包（服务端与客户端各一个 jar）
4) run.bat          先启动服务端，再启动一个或多个客户端
5) run_tests.bat    运行逻辑自测（协议编解码、粘包处理、离线消息测试）
```
