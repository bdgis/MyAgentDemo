package com.agentplatform.web.dto;

import com.agentplatform.persistence.entity.OperationAuditEntity;
import java.time.LocalDateTime;

/**
 * 风险操作留痕的出参。
 *
 * <p>字段名与表一致，但刻意不返回 {@code audit_id}（自增主键对调用方没意义），
 * 并把时间格式化成 ISO 字符串，和会话/附件接口保持同一种时间写法。
 *
 * @param toolCallId 框架的工具调用ID，同一次调用内唯一
 * @param sessionId 所属会话
 * @param toolName 工具名
 * @param toolTitle 工具中文名
 * @param arguments 工具入参（JSON 原文）
 * @param decision APPROVED / DENIED / AUTO_ALLOWED（策略放行，没走确认框）
 * @param decidedBy user=本人点的确认框；system=平台策略或漏答兜底
 * @param reason 拒绝理由或系统说明
 * @param remember 是否勾选「以后都允许」
 * @param outcome 执行结果状态
 * @param resultExcerpt 工具返回内容（截断保存）
 * @param createdAt 请求时间
 */
public record OperationAuditView(
        String toolCallId,
        String sessionId,
        String toolName,
        String toolTitle,
        String arguments,
        String decision,
        String decidedBy,
        String reason,
        boolean remember,
        String outcome,
        String resultExcerpt,
        LocalDateTime createdAt) {

    public static OperationAuditView of(OperationAuditEntity e) {
        return new OperationAuditView(
                e.getToolCallId(),
                e.getSessionId(),
                e.getToolName(),
                e.getToolTitle(),
                e.getArguments(),
                e.getDecision(),
                e.getDecidedBy(),
                e.getReason(),
                e.isRemember(),
                e.getOutcome(),
                e.getResultExcerpt(),
                e.getCreatedAt());
    }
}
