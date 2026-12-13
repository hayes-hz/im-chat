-- =====================================================================
--  即时通讯系统（IMChat）建库脚本
--  目标：MySQL 8.0 / 8.4，字符集 utf8mb4
--  执行：mysql -u root -p --default-character-set=utf8mb4 < sql/schema.sql
--
--  设计说明
--  1) 不使用外键约束：课程演示环境常出现「先删库再建库」的操作，
--     外键会让删除顺序变得敏感；完整性由服务端业务层保证，索引照常建立。
--  2) 好友关系双向各存一条：查「我的好友」恒为 WHERE user_id = ?，
--     单列条件能把索引吃满，不需要 OR 或 UNION。
--  3) 消息单聊群聊共表：单聊用 to_user，群聊用 group_id，便于按时间还原
--     「我参与的全部会话」。is_delivered / is_read 支撑离线补发与已读回执。
--  4) 口令只存 SHA-256 摘要，示例账号口令统一为 123456。
-- =====================================================================

CREATE DATABASE IF NOT EXISTS imchat
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_general_ci;

USE imchat;

-- 重复执行脚本时先清空旧表，保证结果可复现
DROP TABLE IF EXISTS tb_file_transfer;
DROP TABLE IF EXISTS tb_message;
DROP TABLE IF EXISTS tb_group_member;
DROP TABLE IF EXISTS tb_chat_group;
DROP TABLE IF EXISTS tb_friend_request;
DROP TABLE IF EXISTS tb_friend;
DROP TABLE IF EXISTS tb_user;

-- ---------------------------------------------------------------------
-- 用户表
-- ---------------------------------------------------------------------
CREATE TABLE tb_user (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '用户主键',
    username      VARCHAR(64)  NOT NULL                COMMENT '登录名，全局唯一',
    password_hash CHAR(64)     NOT NULL                COMMENT '口令的 SHA-256 十六进制摘要',
    nickname      VARCHAR(64)  NOT NULL DEFAULT ''     COMMENT '昵称，为空时界面回退显示用户名',
    avatar_path   VARCHAR(255) NOT NULL DEFAULT ''     COMMENT '头像文件路径',
    status        VARCHAR(16)  NOT NULL DEFAULT 'OFFLINE' COMMENT 'ONLINE/BUSY/INVISIBLE/OFFLINE',
    last_login    DATETIME     NULL                    COMMENT '最近一次登录时间',
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '注册时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户';

-- ---------------------------------------------------------------------
-- 好友关系表（双向各存一条）
-- ---------------------------------------------------------------------
CREATE TABLE tb_friend (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    user_id    BIGINT      NOT NULL COMMENT '拥有者',
    friend_id  BIGINT      NOT NULL COMMENT '好友',
    group_name VARCHAR(32) NOT NULL DEFAULT '我的好友' COMMENT '好友分组名',
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_friend_pair (user_id, friend_id),
    KEY idx_friend_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '好友关系';

-- ---------------------------------------------------------------------
-- 好友申请表
-- ---------------------------------------------------------------------
CREATE TABLE tb_friend_request (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    from_user  VARCHAR(64)  NOT NULL COMMENT '申请人用户名',
    to_user    VARCHAR(64)  NOT NULL COMMENT '被申请人用户名',
    message    VARCHAR(255) NOT NULL DEFAULT '' COMMENT '申请附言',
    status     VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/ACCEPTED/REJECTED',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_request_to (to_user, status),
    KEY idx_request_from (from_user, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '好友申请';

-- ---------------------------------------------------------------------
-- 群组表
-- ---------------------------------------------------------------------
CREATE TABLE tb_chat_group (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    name         VARCHAR(64)  NOT NULL COMMENT '群名称',
    owner_id     BIGINT       NOT NULL COMMENT '群主用户 id',
    announcement VARCHAR(500) NOT NULL DEFAULT '' COMMENT '群公告，最新一条覆盖旧值',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_group_owner (owner_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '群组';

-- ---------------------------------------------------------------------
-- 群成员表
-- ---------------------------------------------------------------------
CREATE TABLE tb_group_member (
    group_id  BIGINT      NOT NULL,
    user_id   BIGINT      NOT NULL,
    role      VARCHAR(16) NOT NULL DEFAULT 'MEMBER' COMMENT 'OWNER/MEMBER',
    joined_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (group_id, user_id),
    KEY idx_member_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '群成员';

-- ---------------------------------------------------------------------
-- 消息表（单聊 + 群聊）
-- ---------------------------------------------------------------------
CREATE TABLE tb_message (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    from_user    VARCHAR(64)  NOT NULL COMMENT '发送者用户名',
    to_user      VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '单聊接收者；群聊为空串',
    group_id     BIGINT       NOT NULL DEFAULT 0  COMMENT '群聊群号；单聊为 0',
    content      TEXT         NOT NULL COMMENT '正文，图片/文件时存文件名与说明',
    msg_type     VARCHAR(16)  NOT NULL DEFAULT 'TEXT' COMMENT 'TEXT/IMAGE/FILE/SYSTEM',
    is_delivered TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否已投递到在线客户端',
    is_read      TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否已读',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_message_pair (from_user, to_user, created_at),
    KEY idx_message_group (group_id, created_at),
    KEY idx_message_undelivered (to_user, is_delivered)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '消息记录';

-- ---------------------------------------------------------------------
-- 文件传输记录表
-- ---------------------------------------------------------------------
CREATE TABLE tb_file_transfer (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    from_user  VARCHAR(64)  NOT NULL,
    to_user    VARCHAR(64)  NOT NULL,
    file_name  VARCHAR(255) NOT NULL,
    file_size  BIGINT       NOT NULL DEFAULT 0,
    saved_path VARCHAR(500) NOT NULL DEFAULT '' COMMENT '接收端落盘绝对路径',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_file_pair (from_user, to_user, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '文件传输记录';

-- =====================================================================
--  示例数据
--  示例口令统一为 123456，其 SHA-256 摘要为
--  8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92
-- =====================================================================

INSERT INTO tb_user (id, username, password_hash, nickname, avatar_path, status, created_at) VALUES
    (1, 'alice', '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92', '爱丽丝', '', 'OFFLINE', '2026-09-01 09:00:00'),
    (2, 'bob',   '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92', '鲍勃',   '', 'OFFLINE', '2026-09-01 09:05:00'),
    (3, 'carol', '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92', '卡罗尔', '', 'OFFLINE', '2026-09-01 09:10:00'),
    (4, 'david', '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92', '大卫',   '', 'OFFLINE', '2026-09-01 09:20:00');

-- 好友关系：alice<->bob、alice<->carol、bob<->carol（双向各一条）
INSERT INTO tb_friend (user_id, friend_id, group_name, created_at) VALUES
    (1, 2, '同学',     '2026-09-02 10:00:00'),
    (2, 1, '同学',     '2026-09-02 10:00:00'),
    (1, 3, '同学',     '2026-09-02 10:05:00'),
    (3, 1, '同学',     '2026-09-02 10:05:00'),
    (2, 3, '我的好友', '2026-09-02 10:10:00'),
    (3, 2, '我的好友', '2026-09-02 10:10:00');

-- 一条待处理好友申请：david 想加 alice
INSERT INTO tb_friend_request (from_user, to_user, message, status, created_at) VALUES
    ('david', 'alice', '同学你好，我是大卫，想加你为好友', 'PENDING', '2026-09-03 14:00:00');

-- 一个示例群
INSERT INTO tb_chat_group (id, name, owner_id, announcement, created_at) VALUES
    (1, 'Java课程设计交流群', 1, '本周五前提交课程设计报告与源码压缩包。', '2026-09-05 09:00:00');

INSERT INTO tb_group_member (group_id, user_id, role, joined_at) VALUES
    (1, 1, 'OWNER',  '2026-09-05 09:00:00'),
    (1, 2, 'MEMBER', '2026-09-05 09:02:00'),
    (1, 3, 'MEMBER', '2026-09-05 09:03:00');

-- 几条历史聊天记录，便于演示「记录查询」与「分页加载」
INSERT INTO tb_message (from_user, to_user, group_id, content, msg_type, is_delivered, is_read, created_at) VALUES
    ('alice', 'bob', 0, '鲍勃，课程设计的选题你定了吗？',       'TEXT', 1, 1, '2026-09-10 09:00:00'),
    ('bob', 'alice', 0, '我选了即时通讯系统，Socket 那套。',     'TEXT', 1, 1, '2026-09-10 09:01:20'),
    ('alice', 'bob', 0, '巧了，我也想做这个，一起吧。',          'TEXT', 1, 1, '2026-09-10 09:02:40'),
    ('bob', 'alice', 0, '好，我先把协议定下来，定长头加正文。',  'TEXT', 1, 1, '2026-09-10 09:04:00'),
    ('alice', 'bob', 0, '一定要处理粘包，这个最容易出错。',      'TEXT', 1, 0, '2026-09-10 09:05:30');

INSERT INTO tb_message (from_user, to_user, group_id, content, msg_type, is_delivered, is_read, created_at) VALUES
    ('alice', '', 1, '群公告已更新，大家看一下。',              'TEXT', 1, 1, '2026-09-11 10:00:00'),
    ('bob',   '', 1, '收到。',                                 'TEXT', 1, 1, '2026-09-11 10:01:00'),
    ('carol', '', 1, '我今天把界面部分做完。',                  'TEXT', 1, 0, '2026-09-11 10:02:00');
