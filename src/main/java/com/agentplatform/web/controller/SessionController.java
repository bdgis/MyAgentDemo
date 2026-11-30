package com.agentplatform.web.controller;

import com.agentplatform.common.Result;
import com.agentplatform.runtime.chat.ChatService;
import com.agentplatform.runtime.chat.SessionQueryService;
import com.agentplatform.web.CurrentUser;
import com.agentplatform.web.dto.SessionDetailView;
import com.agentplatform.web.dto.SessionSummaryView;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话接口：历史会话列表、详情、新建、删除、清空上下文。
 *
 * <p>这里没有「会话表」—— 列表和标题都是从框架的 {@code AgentStateStore}（表
 * {@code agentscope_sessions}）里派生出来的，见 {@link SessionQueryService}。
 * 因此「新建会话」只是拿一个服务端生成的 sessionId，第一次发消息时框架才真正落状态，
 * 不会出现建了个空会话、列表里挂着的脏数据。
 */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    private final SessionQueryService sessionQueryService;
    private final ChatService chatService;

    public SessionController(SessionQueryService sessionQueryService, ChatService chatService) {
        this.sessionQueryService = sessionQueryService;
        this.chatService = chatService;
    }

    /** GET /api/sessions?limit=50 —— 当前用户的历史会话，按最后活跃时间倒序 */
    @GetMapping
    public Result<List<SessionSummaryView>> list(
            CurrentUser user,
            @RequestParam(defaultValue = "" + SessionQueryService.DEFAULT_LIMIT) int limit) {
        return Result.ok(sessionQueryService.list(user.userId(), limit));
    }

    /** POST /api/sessions —— 新建会话，返回 sessionId，前端拿它发第一条消息 */
    @PostMapping
    public Result<Map<String, String>> create(CurrentUser user) {
        String sessionId = chatService.resolveSessionId(null);
        return Result.ok(Map.of("sessionId", sessionId, "userId", user.userId()));
    }

    /** GET /api/sessions/{sessionId} —— 会话详情（消息 + 附件 + 待确认 + 当前可见技能） */
    @GetMapping("/{sessionId}")
    public Result<SessionDetailView> detail(CurrentUser user, @PathVariable String sessionId) {
        return Result.ok(sessionQueryService.detail(user.userId(), sessionId));
    }

    /** DELETE /api/sessions/{sessionId} —— 删除整个会话（含框架状态） */
    @DeleteMapping("/{sessionId}")
    public Result<Void> delete(CurrentUser user, @PathVariable String sessionId) {
        sessionQueryService.delete(user.userId(), sessionId);
        return Result.ok();
    }

    /**
     * POST /api/sessions/{sessionId}/clear —— 只清空上下文，保留会话本身。
     *
     * <p>对应前端「在此会话内重新开始」：附件记录仍在，历史消息不再送入模型。
     */
    @PostMapping("/{sessionId}/clear")
    public Result<Void> clear(CurrentUser user, @PathVariable String sessionId) {
        sessionQueryService.clearContext(user.userId(), sessionId);
        return Result.ok();
    }
}
