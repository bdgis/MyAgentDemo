-- ============================================================================
-- 自建表：只建 AgentScope 框架没有的概念
--   ai_user            用户（框架无用户概念，只有 userId 字符串）
--   ai_group           小组（skill 授权单位）
--   ai_group_member    小组成员关系
--   ai_attachment      会话附件
--   ai_operation_audit 风险工具的操作留痕（谁、什么时候、批准了什么）
--
-- 框架自己建的三张表不在这里出现，由 Bean 初始化时的 createIfNotExist=true 负责：
--   agentscope_sessions          —— 会话上下文、权限规则、工具状态（JdbcAgentStateStore）
--   agentscope_skills            —— skill 正文 + 权限元数据 metadata_json（MysqlSkillRepository）
--   agentscope_skill_resources   —— skill 附属脚本/参考文件
-- 我们不给这三张表写 mapper，也不加列，避免和框架的 DDL 漂移。
--
-- 本脚本每次启动都执行，所以全部用 IF NOT EXISTS / 条件插入保证幂等，
-- 且幂等方式要选「不会把用户删过的数据又插回来」的那种，见 data.sql 的说明。
-- ============================================================================

-- 用户表：user_id 同时作为 AgentScope RuntimeContext 的 userId，是全系统的隔离主键
-- display_name 唯一：登录页只填姓名，姓名就是「找到我」的查询键，重复会直接登到别人账号上
CREATE TABLE IF NOT EXISTS ai_user (
    user_id      VARCHAR(64)  NOT NULL COMMENT '用户ID，同时作为框架的 userId 槽位',
    display_name VARCHAR(64)  NOT NULL COMMENT '界面展示名，登录时唯一',
    dept         VARCHAR(64)  NULL COMMENT '所属部门，仅展示用',
    enabled      TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否启用',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id),
    UNIQUE KEY uk_user_display_name (display_name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '平台用户（框架无用户概念，自建）';

-- 已经建过 ai_user 的库不会有上面那条唯一索引（CREATE TABLE IF NOT EXISTS 整句被跳过），
-- 这里补一次。MySQL 没有 ADD INDEX IF NOT EXISTS，所以先查 information_schema 再动态执行。
SET @has_uk := (SELECT COUNT(1) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ai_user'
      AND INDEX_NAME = 'uk_user_display_name');
SET @ddl := IF(@has_uk > 0, 'DO 0',
    'ALTER TABLE ai_user ADD UNIQUE KEY uk_user_display_name (display_name)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 小组表：skill 的授权单位
CREATE TABLE IF NOT EXISTS ai_group (
    group_id   VARCHAR(64) NOT NULL COMMENT '小组ID',
    name       VARCHAR(64) NOT NULL COMMENT '小组名称',
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (group_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '小组（skill 按小组授权的单位）';

-- 小组成员关系：一个用户可属于多个小组
CREATE TABLE IF NOT EXISTS ai_group_member (
    group_id   VARCHAR(64) NOT NULL,
    user_id    VARCHAR(64) NOT NULL,
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (group_id, user_id),
    KEY idx_member_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '小组成员（多对多）';

-- 上传附件：框架没有附件表，原文与抽取文本都落这里，方便审计与重复使用
CREATE TABLE IF NOT EXISTS ai_attachment (
    attachment_id    VARCHAR(64)  NOT NULL COMMENT '附件ID，对话时按ID引用',
    session_id       VARCHAR(64)  NOT NULL COMMENT '所属会话',
    user_id          VARCHAR(64)  NOT NULL COMMENT '上传者',
    file_name        VARCHAR(255) NOT NULL,
    content_type     VARCHAR(128) NULL COMMENT 'MIME，决定走文本注入还是多模态',
    size_bytes       BIGINT       NOT NULL COMMENT '原始字节数',
    sha256           CHAR(64)     NULL COMMENT '内容指纹，用于去重与校验',
    text_content     MEDIUMTEXT   NULL COMMENT '抽取出的纯文本（pdf/docx/txt 类）',
    binary_content   LONGBLOB     NULL COMMENT '上传文件的原始字节（图片和文档都存）',
    text_truncated   TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '抽取文本是否被截断',
    parse_status     VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PARSED/UNSUPPORTED/FAILED',
    error_message    VARCHAR(512) NULL COMMENT '解析失败原因',
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (attachment_id),
    KEY idx_attach_session (session_id, created_at),
    KEY idx_attach_user (user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '会话附件（框架无附件概念，自建）';

-- 风险操作留痕：资金/变更类工具的一次调用一行，记录「谁请求 → 用户怎么决定 → 最终执行结果」。
--
-- 为什么必须落库而不能只打日志：日志会随容器重建丢失，也无法按用户/会话追溯；
-- 而「上周三谁批准了这笔退款」是这类运营助手上生产后第一个被问到的问题。
--
-- 为什么唯一键是 (session_id, tool_call_id) 而不是 tool_call_id：
-- 框架的 toolCallId 只在一次会话内唯一（模型返回的 call_xxx），跨会话可能重名。
--
-- 写入是 upsert：确认时先落一条只有 decision 的行，执行完再补 outcome，
-- 所以两侧都允许字段为空，见 OperationAuditMapper.xml 的 COALESCE。
CREATE TABLE IF NOT EXISTS ai_operation_audit (
    audit_id       BIGINT       NOT NULL AUTO_INCREMENT,
    tool_call_id   VARCHAR(64)  NOT NULL COMMENT '框架的工具调用ID',
    session_id     VARCHAR(64)  NOT NULL COMMENT '所属会话',
    user_id        VARCHAR(64)  NOT NULL COMMENT '发起人',
    tool_name      VARCHAR(64)  NOT NULL COMMENT '工具名',
    tool_title     VARCHAR(64)  NULL COMMENT '工具中文名，方便直接看表',
    arguments      MEDIUMTEXT   NULL COMMENT '工具入参（JSON 原文）',
    decision       VARCHAR(16)  NULL COMMENT 'APPROVED/DENIED；NULL=没走确认框',
    decided_by     VARCHAR(16)  NULL COMMENT 'user=本人点确认框；system=平台策略或超时兜底',
    reason         VARCHAR(512) NULL COMMENT '拒绝理由或系统兜底说明',
    remember       TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否勾选「以后都允许」',
    outcome        VARCHAR(16)  NULL COMMENT '执行结果：SUCCESS/ERROR/DENIED…',
    result_excerpt MEDIUMTEXT   NULL COMMENT '工具返回内容（截断保存）',
    created_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '请求时间',
    updated_at     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (audit_id),
    UNIQUE KEY uk_audit_tool_call (session_id, tool_call_id),
    KEY idx_audit_user_time (user_id, created_at),
    KEY idx_audit_tool_time (tool_name, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT '风险工具操作留痕（框架无审计概念，自建）';
