-- phpMyAdmin SQL Dump
-- version 5.2.0
-- https://www.phpmyadmin.net/
--
-- 主机： localhost
-- 生成日期： 2023-10-11 15:29:40
-- 服务器版本： 8.0.24
-- PHP 版本： 8.1.12

SET
SQL_MODE = "NO_AUTO_VALUE_ON_ZERO";
START TRANSACTION;
SET
time_zone = "+00:00";


/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!40101 SET NAMES utf8mb4 */;

--
-- 数据库： `bot`
--

-- --------------------------------------------------------

--
-- 表的结构 `botrecord`
--

CREATE TABLE `botrecord`
(
    `rid`            int                                                          NOT NULL,
    `groupId`        varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL,
    `userId`         varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL,
    `joinTimestamp`  varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL,
    `violationCount` int                                                          NOT NULL DEFAULT '0',
    `normalCount`    int                                                          NOT NULL DEFAULT '0',
    `floodCount`     int                                                          NOT NULL DEFAULT '0' COMMENT '反刷屏触发次数,阶梯禁言用(新增)',
    `lastMessage`    text CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

--
-- 表的结构 `groupinfo`
--

CREATE TABLE `groupinfo`
(
    `id`                         int                                                          NOT NULL,
    `groupId`                    varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci          DEFAULT NULL,
    `ownerAndAnonymousAdmins`    varchar(1000) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci        DEFAULT NULL,
    `groupName`                  varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci          DEFAULT NULL,
    `keyWords`                   longtext CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci,
    `antiFloodSetting`           varchar(50) COLLATE utf8mb4_general_ci                       NOT NULL DEFAULT '3,5',
    `captchaMode`                varchar(50) COLLATE utf8mb4_general_ci                       NOT NULL DEFAULT 'compute',
    `keyWordsFlag`               varchar(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'notallow',
    `deleteKeywordFlag`          varchar(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'notdelete',
    `settingTimeStamp`           varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci          DEFAULT NULL,
    `intoGroupCheckFlag`         varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'close',
    `intoGroupWelcomeFlag`       varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'close',
    `intoGroupUserNameCheckFlag` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'close',
    `aiFlag`                     varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'close',
    `crontabFlag`                varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'close',
    `nightModeFlag`              varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'close',
    `canSendMediaFlag`           varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'close',
    `clearInfoFlag`              varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'close',
    `reportFlag`                 varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'close',
    `antiFloodFlag`              varchar(50) COLLATE utf8mb4_general_ci                       NOT NULL DEFAULT 'close',
    `channelSpamFlag`            varchar(50) COLLATE utf8mb4_general_ci                       NOT NULL DEFAULT 'close',
    `antiRaidFlag`               varchar(50) COLLATE utf8mb4_general_ci                       NOT NULL DEFAULT 'close' COMMENT 'Anti-Raid防轰炸开关(新增)',
    `antiRaidSetting`            varchar(50) COLLATE utf8mb4_general_ci                       NOT NULL DEFAULT '60,5' COMMENT 'Anti-Raid参数:秒,人数(新增)',
    `globalBanFlag`              varchar(50) COLLATE utf8mb4_general_ci                       NOT NULL DEFAULT 'close' COMMENT '跨群联动封禁开关(新增)',
    `casCheckFlag`               varchar(50) COLLATE utf8mb4_general_ci                       NOT NULL DEFAULT 'close' COMMENT 'CAS公共反垃圾名单检查开关(新增)',
    `backup`                     longtext COLLATE utf8mb4_general_ci
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

--
-- 转储表的索引
--

--
-- 表的索引 `botrecord`
--
ALTER TABLE `botrecord`
    ADD PRIMARY KEY (`rid`),
  ADD KEY `groupId` (`groupId`),
  ADD KEY `userId` (`userId`),
  ADD KEY `joinTimestamp` (`joinTimestamp`),
  ADD KEY `violationCount` (`violationCount`),
  ADD KEY `normalCount` (`normalCount`);
ALTER TABLE `botrecord`
    ADD FULLTEXT KEY `lastMessage` (`lastMessage`);

--
-- 表的索引 `groupinfo`
--
ALTER TABLE `groupinfo`
    ADD PRIMARY KEY (`id`),
  ADD UNIQUE KEY `groupId` (`groupId`),
  ADD KEY `settingTimeStamp` (`settingTimeStamp`),
  ADD KEY `groupName` (`groupName`),
  ADD KEY `keyWordsFlag` (`keyWordsFlag`),
  ADD KEY `deleteKeywordFlag` (`deleteKeywordFlag`),
  ADD KEY `intoGroupCheckFlag` (`intoGroupCheckFlag`),
  ADD KEY `intoGroupWelcomeFlag` (`intoGroupWelcomeFlag`),
  ADD KEY `intoGroupUserNameCheckFlag` (`intoGroupUserNameCheckFlag`),
  ADD KEY `aiFlag` (`aiFlag`),
  ADD KEY `crontabFlag` (`crontabFlag`),
  ADD KEY `nightModeFlag` (`nightModeFlag`),
  ADD KEY `reportFlag` (`reportFlag`),
  ADD KEY `canSendMediaFlag` (`canSendMediaFlag`),
  ADD KEY `clearInfoFlag` (`clearInfoFlag`),
  ADD KEY `antiFloodFlag` (`antiFloodFlag`),
  ADD KEY `antiFloodSetting` (`antiFloodSetting`),
  ADD KEY `channelSpamFlag` (`channelSpamFlag`),
  ADD KEY `captchaMode` (`captchaMode`);
ALTER TABLE `groupinfo`
    ADD FULLTEXT KEY `ownerAndAnonymousAdmins` (`ownerAndAnonymousAdmins`);
ALTER TABLE `groupinfo`
    ADD FULLTEXT KEY `keyWords` (`keyWords`);
ALTER TABLE `groupinfo`
    ADD FULLTEXT KEY `backup` (`backup`);

--
-- 在导出的表使用AUTO_INCREMENT
--

--
-- 使用表AUTO_INCREMENT `botrecord`
--
ALTER TABLE `botrecord`
    MODIFY `rid` int NOT NULL AUTO_INCREMENT;

--
-- 使用表AUTO_INCREMENT `groupinfo`
--
ALTER TABLE `groupinfo`
    MODIFY `id` int NOT NULL AUTO_INCREMENT;

-- --------------------------------------------------------

--
-- 表的结构 `globalban` (新增:跨群联动封禁)
--
CREATE TABLE `globalban`
(
    `rid`           bigint                                                        NOT NULL,
    `userId`        varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci  NOT NULL,
    `reason`        varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci  NULL COMMENT '封禁原因',
    `sourceGroupId` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci   NULL COMMENT '发起封禁的群',
    `createTime`    varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci   NULL COMMENT 'yyyy-MM-dd HH:mm:ss'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

--
-- 表的索引 `globalban`
--
ALTER TABLE `globalban`
    ADD PRIMARY KEY (`rid`),
    ADD UNIQUE KEY `uk_userId` (`userId`);

--
-- 使用表AUTO_INCREMENT `globalban`
--
ALTER TABLE `globalban`
    MODIFY `rid` bigint NOT NULL AUTO_INCREMENT;

-- --------------------------------------------------------

--
-- 表的结构 `auditlog` (新增:处罚审计日志)
--
CREATE TABLE `auditlog`
(
    `rid`        bigint                                                        NOT NULL,
    `groupId`    varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci   NULL,
    `userId`     varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci   NULL,
    `action`     varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci   NULL COMMENT '动作:AI_TEXT_DELETE/AI_MEDIA_DELETE/AI_VIOLATION_LIMIT/FLOOD_PUNISH/APPEAL_*等',
    `reason`     varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci  NULL COMMENT '处罚原因',
    `modelReply` varchar(1000) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci NULL COMMENT 'AI原始返回(截断)',
    `messageId`  varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci   NULL,
    `createTime` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci   NULL COMMENT 'yyyy-MM-dd HH:mm:ss'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

--
-- 表的索引 `auditlog`
--
ALTER TABLE `auditlog`
    ADD PRIMARY KEY (`rid`),
    ADD KEY `idx_gid_uid` (`groupId`, `userId`),
    ADD KEY `idx_createTime` (`createTime`);

--
-- 使用表AUTO_INCREMENT `auditlog`
--
ALTER TABLE `auditlog`
    MODIFY `rid` bigint NOT NULL AUTO_INCREMENT;
COMMIT;

/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;