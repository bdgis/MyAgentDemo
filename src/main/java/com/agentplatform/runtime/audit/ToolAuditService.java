package com.agentplatform.runtime.audit;

import com.agentplatform.persistence.entity.OperationAuditEntity;
import com.agentplatform.persistence.mapper.OperationAuditMapper;
import com.agentplatform.runtime.tool.ToolCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ToolUseBlock;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 风险工具的操作留痕（落库到自建表 {@code ai_operation_audit}）。
 *
 * <p>框架的权限引擎只负责「拦下来问用户」，问完不留账；日志又会随容器重建丢失。
 * 对「会动钱」的运营助手来说这不够：上生产后一定要能回答「这笔退款是谁、什么时候批的」。
 * 所以这里把三段信息收敛成一行：请求了什么（arguments）→ 用户怎么决定（decision）→ 结果如何（outcome）。
 *
 * <p>三条刻意的设计：
 * <ol>
 *   <li><b>只记需要确认的工具</b>：只读查询量太大、没有审计价值，会把真正的资金操作淹掉；</li>
 *   <li><b>绝不影响主流程</b>：所有方法内部吞异常只告警。审计写失败是运维问题，
 *       让用户这轮对话直接报错是事故；</li>
 *   <li><b>分段补齐</b>：决策和执行结果来自两次不同的请求，靠 upsert 的 COALESCE 合成一行。</li>
 * </ol>
 */
@Service
public class ToolAuditService {

    private static final Logger log = LoggerFactory.getLogger(ToolAuditService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    /** 留痕里工具返回的字数上限：够追溯，又不至于把审计表写成第二份会话记录 */
    private static final int MAX_RESULT_CHARS = 8_000;
    /** 没有确认框参与（白名单或「以后都允许」放行）时填的决策值 */
    private static final String DECISION_AUTO = "AUTO_ALLOWED";

    private final OperationAuditMapper auditMapper;
    private final ToolCatalog toolCatalog;

    public ToolAuditService(OperationAuditMapper auditMapper, ToolCatalog toolCatalog) {
        this.auditMapper = auditMapper;
        this.toolCatalog = toolCatalog;
    }

    /**
     * 记用户在确认框上的决策。
     *
     * @param decidedByUser false 表示前端漏答、由系统按拒绝兜底，留痕要能区分出这一点
     */
    public void recordDecision(
            String userId,
            String sessionId,
            ToolUseBlock toolCall,
            boolean approved,
            String reason,
            boolean remember,
            boolean decidedByUser) {
        if (!shouldAudit(toolCall.getName()) || blank(toolCall.getId())) {
            return;
        }
        OperationAuditEntity row = base(userId, sessionId, toolCall.getId(), toolCall.getName());
        row.setDecision(approved ? OperationAuditEntity.DECISION_APPROVED : OperationAuditEntity.DECISION_DENIED);
        row.setDecidedBy(decidedByUser ? OperationAuditEntity.DECIDED_BY_USER : OperationAuditEntity.DECIDED_BY_SYSTEM);
        row.setReason(cut(reason, 500));
        row.setRemember(remember);
        row.setArguments(toJson(toolCall.getInput()));
        save(row);
    }

    /**
     * 记工具的执行结果。
     *
     * <p>如果这一行还没有决策（免确认直接执行），补一条 {@code AUTO_ALLOWED}，
     * 让「用户批准的」和「策略放行的」在表里一眼分得开。
     */
    public void recordOutcome(
            String userId,
            String sessionId,
            String toolCallId,
            String toolName,
            String rawArguments,
            String outcome,
            String resultText) {
        if (!shouldAudit(toolName) || blank(toolCallId)) {
            return;
        }
        try {
            OperationAuditEntity existing = auditMapper.findByToolCall(sessionId, toolCallId);
            OperationAuditEntity row = base(userId, sessionId, toolCallId, toolName);
            row.setOutcome(cut(outcome, 16));
            row.setResultExcerpt(cut(resultText, MAX_RESULT_CHARS));
            if (existing == null || blank(existing.getDecision())) {
                row.setDecision(DECISION_AUTO);
                row.setDecidedBy(OperationAuditEntity.DECIDED_BY_SYSTEM);
                row.setReason("平台策略放行，未走确认框");
            }
            if (existing == null && !blank(rawArguments)) {
                row.setArguments(cut(rawArguments, MAX_RESULT_CHARS));
            }
            save(row);
        } catch (Exception e) {
            log.warn("风险操作结果留痕失败 user={}, session={}, tool={}: {}", userId, sessionId, toolName, e.getMessage());
        }
    }

    /** 一次会话内的留痕（会话详情用） */
    public List<OperationAuditEntity> listBySession(String userId, String sessionId) {
        return auditMapper.listBySession(sessionId, userId);
    }

    /** 某用户最近的留痕（交付验证、后续审计页面用） */
    public List<OperationAuditEntity> listRecent(String userId, int limit) {
        return auditMapper.listRecentByUser(userId, limit <= 0 ? 50 : Math.min(limit, 200));
    }

    /** 删会话时清掉它的留痕 */
    public int deleteBySession(String userId, String sessionId) {
        return auditMapper.deleteBySession(sessionId, userId);
    }

    // ------------------------------------------------------------------

    private OperationAuditEntity base(String userId, String sessionId, String toolCallId, String toolName) {
        OperationAuditEntity row = new OperationAuditEntity();
        row.setToolCallId(toolCallId);
        row.setSessionId(sessionId);
        row.setUserId(userId);
        row.setToolName(toolName);
        row.setToolTitle(toolCatalog.viewOf(toolName).title());
        return row;
    }

    /** 只审计「需要用户确认」的工具，只读查询不进审计表 */
    private boolean shouldAudit(String toolName) {
        return toolName != null && toolCatalog.viewOf(toolName).requiresConfirm();
    }

    private void save(OperationAuditEntity row) {
        try {
            auditMapper.upsert(row);
        } catch (Exception e) {
            log.warn("风险操作留痕写库失败 tool={}, callId={}: {}", row.getToolName(), row.getToolCallId(), e.getMessage());
        }
    }

    private static String toJson(Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(input);
        } catch (Exception e) {
            return String.valueOf(input);
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String cut(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) + "…" : value;
    }
}
