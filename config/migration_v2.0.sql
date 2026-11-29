-- ============================================================
-- RezeGuardBot v2.0 增量迁移脚本
-- 适用:已按旧版 bot.sql 初始化过的存量数据库
-- 全新部署请直接导入 bot.sql,无需执行本文件
-- 可重复执行(使用 IF NOT EXISTS / IF NOT COLUMN 判空)
-- ============================================================

SET NAMES utf8mb4;

-- 1. 处罚审计日志表
CREATE TABLE IF NOT EXISTS `auditlog`
(
    `rid`        bigint       NOT NULL AUTO_INCREMENT,
    `groupId`    varchar(50)  NULL,
    `userId`     varchar(50)  NULL,
    `action`     varchar(50)  NULL COMMENT '动作:AI_TEXT_DELETE/AI_MEDIA_DELETE/AI_VIOLATION_LIMIT/FLOOD_PUNISH/APPEAL_*等',
    `reason`     varchar(500) NULL COMMENT '处罚原因',
    `modelReply` varchar(1000) NULL COMMENT 'AI原始返回(截断)',
    `messageId`  varchar(50)  NULL,
    `createTime` varchar(50)  NULL COMMENT 'yyyy-MM-dd HH:mm:ss',
    PRIMARY KEY (`rid`),
    KEY `idx_gid_uid` (`groupId`, `userId`),
    KEY `idx_createTime` (`createTime`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci;

-- 2. botrecord 增加反刷屏触发计数(阶梯禁言)
SET @have_flood := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'botrecord' AND COLUMN_NAME = 'floodCount');
SET @sql_flood := IF(@have_flood = 0,
    'ALTER TABLE `botrecord` ADD COLUMN `floodCount` int NOT NULL DEFAULT ''0'' COMMENT ''反刷屏触发次数,阶梯禁言用'' AFTER `normalCount`',
    'SELECT 1');
PREPARE stmt_flood FROM @sql_flood;
EXECUTE stmt_flood;
DEALLOCATE PREPARE stmt_flood;

-- 3. 跨群联动封禁表
CREATE TABLE IF NOT EXISTS `globalban`
(
    `rid`          bigint      NOT NULL AUTO_INCREMENT,
    `userId`       varchar(50) NOT NULL,
    `reason`       varchar(500) NULL COMMENT '封禁原因',
    `sourceGroupId` varchar(50) NULL COMMENT '发起封禁的群',
    `createTime`   varchar(50)  NULL COMMENT 'yyyy-MM-dd HH:mm:ss',
    PRIMARY KEY (`rid`),
    UNIQUE KEY `uk_userId` (`userId`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci;

-- 4. groupinfo 增加新开关列
SET @have_antiraid := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'groupinfo' AND COLUMN_NAME = 'antiRaidFlag');
SET @sql_antiraid := IF(@have_antiraid = 0,
    'ALTER TABLE `groupinfo` ADD COLUMN `antiRaidFlag` varchar(50) NOT NULL DEFAULT ''close'' COMMENT ''Anti-Raid防轰炸开关'' AFTER `channelSpamFlag`',
    'SELECT 1');
PREPARE stmt1 FROM @sql_antiraid; EXECUTE stmt1; DEALLOCATE PREPARE stmt1;

SET @have_antiraidset := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'groupinfo' AND COLUMN_NAME = 'antiRaidSetting');
SET @sql_antiraidset := IF(@have_antiraidset = 0,
    'ALTER TABLE `groupinfo` ADD COLUMN `antiRaidSetting` varchar(50) NOT NULL DEFAULT ''60,5'' COMMENT ''Anti-Raid参数:秒,人数'' AFTER `antiRaidFlag`',
    'SELECT 1');
PREPARE stmt2 FROM @sql_antiraidset; EXECUTE stmt2; DEALLOCATE PREPARE stmt2;

SET @have_gban := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'groupinfo' AND COLUMN_NAME = 'globalBanFlag');
SET @sql_gban := IF(@have_gban = 0,
    'ALTER TABLE `groupinfo` ADD COLUMN `globalBanFlag` varchar(50) NOT NULL DEFAULT ''close'' COMMENT ''跨群联动封禁开关'' AFTER `antiRaidSetting`',
    'SELECT 1');
PREPARE stmt3 FROM @sql_gban; EXECUTE stmt3; DEALLOCATE PREPARE stmt3;

SET @have_cas := (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'groupinfo' AND COLUMN_NAME = 'casCheckFlag');
SET @sql_cas := IF(@have_cas = 0,
    'ALTER TABLE `groupinfo` ADD COLUMN `casCheckFlag` varchar(50) NOT NULL DEFAULT ''close'' COMMENT ''CAS公共反垃圾名单检查开关'' AFTER `globalBanFlag`',
    'SELECT 1');
PREPARE stmt4 FROM @sql_cas; EXECUTE stmt4; DEALLOCATE PREPARE stmt4;
