-- ============================================================
-- 个人项目门户演示库
-- 适用模块：stock-service、account-service
-- 执行方式：mysql -uroot -p < docs/sql/init.sql
-- ============================================================

CREATE DATABASE IF NOT EXISTS `show_nacos`
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_general_ci;

USE `show_nacos`;

-- 库存表
CREATE TABLE IF NOT EXISTS `t_stock` (
    `id`           BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `product_id`   BIGINT        NOT NULL COMMENT '商品 ID',
    `product_name` VARCHAR(128)  NOT NULL COMMENT '商品名称',
    `price`        DECIMAL(10, 2) NOT NULL DEFAULT 0.00 COMMENT '单价',
    `stock`        INT           NOT NULL DEFAULT 0 COMMENT '剩余库存',
    `create_time`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_product_id` (`product_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '库存表';

-- 账户表
CREATE TABLE IF NOT EXISTS `t_account` (
    `id`          BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`     BIGINT         NOT NULL COMMENT '用户 ID',
    `user_name`   VARCHAR(64)    NOT NULL COMMENT '用户名',
    `balance`     DECIMAL(12, 2) NOT NULL DEFAULT 0.00 COMMENT '账户余额',
    `create_time` DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time` DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_id` (`user_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '账户表';

-- Seata AT 模式回滚日志表（分支事务必需）
CREATE TABLE IF NOT EXISTS `undo_log` (
    `branch_id`     BIGINT       NOT NULL COMMENT '分支事务 ID',
    `xid`           VARCHAR(128) NOT NULL COMMENT '全局事务 ID',
    `context`       VARCHAR(128) NOT NULL COMMENT '上下文，用于序列化校验',
    `rollback_info` LONGBLOB     NOT NULL COMMENT '回滚信息',
    `log_status`    INT          NOT NULL COMMENT '0-正常 1-全局已完成',
    `log_created`   DATETIME(6)  NOT NULL COMMENT '创建时间',
    `log_modified`  DATETIME(6)  NOT NULL COMMENT '修改时间',
    `ext`           VARCHAR(100) DEFAULT NULL COMMENT '扩展字段',
    PRIMARY KEY (`branch_id`, `xid`),
    UNIQUE KEY `ux_undo_log` (`xid`, `branch_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = 'Seata AT 回滚日志';

-- 小说表（novel-service）
CREATE TABLE IF NOT EXISTS `t_novel` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `title`         VARCHAR(255) NOT NULL COMMENT '书名',
    `author`        VARCHAR(128)          DEFAULT NULL COMMENT '作者',
    `cover_url`     VARCHAR(512)          DEFAULT NULL COMMENT '封面地址',
    `source_url`    VARCHAR(512)          DEFAULT NULL COMMENT '抓取来源（目录页地址）',
    `intro`         VARCHAR(1000)         DEFAULT NULL COMMENT '简介',
    `chapter_count` INT          NOT NULL DEFAULT 0 COMMENT '章节数',
    `word_count`    INT          NOT NULL DEFAULT 0 COMMENT '总字数（不含空白）',
    `status`        TINYINT      NOT NULL DEFAULT 0 COMMENT '0-正常 1-导入中 2-导入失败',
    `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_source_url` (`source_url`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '小说书架';

-- 小说章节表（novel-service）
CREATE TABLE IF NOT EXISTS `t_novel_chapter` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `novel_id`      BIGINT       NOT NULL COMMENT '小说 ID',
    `chapter_index` INT          NOT NULL COMMENT '章节序号，从 1 开始',
    `title`         VARCHAR(255) NOT NULL COMMENT '章节标题',
    `content`       LONGTEXT     NOT NULL COMMENT '正文',
    `word_count`    INT          NOT NULL DEFAULT 0 COMMENT '字数（不含空白）',
    `source_url`    VARCHAR(512)          DEFAULT NULL COMMENT '章节来源地址',
    `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_novel_index` (`novel_id`, `chapter_index`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '小说章节';

-- 演示数据（已存在则跳过，不覆盖业务数据）
INSERT IGNORE INTO `t_stock` (`product_id`, `product_name`, `price`, `stock`)
VALUES (1001, '机械键盘', 399.00, 100),
       (1002, '人体工学椅', 1299.00, 50),
       (1003, '降噪耳机', 899.00, 80);

INSERT IGNORE INTO `t_account` (`user_id`, `user_name`, `balance`)
VALUES (1, 'demo-user', 10000.00),
       (2, 'alice', 5000.00);
