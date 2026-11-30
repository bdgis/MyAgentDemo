package com.agentplatform.persistence.entity;

import java.time.LocalDateTime;

/**
 * 风险工具的操作留痕。对应自建表 ai_operation_audit。
 *
 * <p>一行 = 「某用户在某会话里请求执行一次风险工具」，生命周期分两段写入：
 * <ol>
 *   <li>用户在确认框点「同意/拒绝」时写 {@code decision}/{@code reason}；</li>
 *   <li>框架回传工具结果时补 {@code outcome}/{@code resultExcerpt}。</li>
 * </ol>
 * 所以除了 {@code (sessionId, toolCallId)} 和用户、工具名之外，其余字段都可能为 null：
 * null 的含义是「这一段还没发生」，不是「没记录」。
 */
public class OperationAuditEntity {

    /** 用户点了「同意」 */
    public static final String DECISION_APPROVED = "APPROVED";
    /** 用户点了「拒绝」，或前端漏答被系统按拒绝兜底 */
    public static final String DECISION_DENIED = "DENIED";

    /** 决策来自确认框背后的真人 */
    public static final String DECIDED_BY_USER = "user";
    /** 决策来自平台策略（免确认白名单）或系统兜底（漏答、全拒） */
    public static final String DECIDED_BY_SYSTEM = "system";

    private Long auditId;
    private String toolCallId;
    private String sessionId;
    private String userId;
    private String toolName;
    private String toolTitle;
    private String arguments;
    private String decision;
    private String decidedBy;
    private String reason;
    private boolean remember;
    private String outcome;
    private String resultExcerpt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getAuditId() {
        return auditId;
    }

    public void setAuditId(Long auditId) {
        this.auditId = auditId;
    }

    public String getToolCallId() {
        return toolCallId;
    }

    public void setToolCallId(String toolCallId) {
        this.toolCallId = toolCallId;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getToolName() {
        return toolName;
    }

    public void setToolName(String toolName) {
        this.toolName = toolName;
    }

    public String getToolTitle() {
        return toolTitle;
    }

    public void setToolTitle(String toolTitle) {
        this.toolTitle = toolTitle;
    }

    public String getArguments() {
        return arguments;
    }

    public void setArguments(String arguments) {
        this.arguments = arguments;
    }

    public String getDecision() {
        return decision;
    }

    public void setDecision(String decision) {
        this.decision = decision;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public void setDecidedBy(String decidedBy) {
        this.decidedBy = decidedBy;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public boolean isRemember() {
        return remember;
    }

    public void setRemember(boolean remember) {
        this.remember = remember;
    }

    public String getOutcome() {
        return outcome;
    }

    public void setOutcome(String outcome) {
        this.outcome = outcome;
    }

    public String getResultExcerpt() {
        return resultExcerpt;
    }

    public void setResultExcerpt(String resultExcerpt) {
        this.resultExcerpt = resultExcerpt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
