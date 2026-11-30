package com.agentplatform.web.controller;

import com.agentplatform.common.Result;
import com.agentplatform.runtime.audit.ToolAuditService;
import com.agentplatform.web.CurrentUser;
import com.agentplatform.web.dto.OperationAuditView;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 风险操作留痕查询：这些记录是「谁在什么时候批准了哪笔资金操作」的唯一凭据。
 *
 * <p>只查自己的：所有查询都带当前用户，跨用户的记录一律表现为「没有」。
 * 本期没有做审计页面，接口先给出来，方便交付验证和后续接审计后台。
 */
@RestController
@RequestMapping("/api/audit")
public class AuditController {

    private final ToolAuditService auditService;

    public AuditController(ToolAuditService auditService) {
        this.auditService = auditService;
    }

    /** GET /api/audit/operations?limit=50 —— 我最近的风险操作留痕 */
    @GetMapping("/operations")
    public Result<List<OperationAuditView>> recent(
            CurrentUser user, @RequestParam(defaultValue = "50") int limit) {
        return Result.ok(auditService.listRecent(user.userId(), limit).stream().map(OperationAuditView::of).toList());
    }

    /** GET /api/audit/operations/session/{sessionId} —— 某个会话里动过的风险操作 */
    @GetMapping("/operations/session/{sessionId}")
    public Result<List<OperationAuditView>> bySession(CurrentUser user, @PathVariable String sessionId) {
        return Result.ok(auditService.listBySession(user.userId(), sessionId).stream().map(OperationAuditView::of).toList());
    }
}
