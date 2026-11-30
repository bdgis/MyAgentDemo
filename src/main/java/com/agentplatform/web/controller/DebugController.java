package com.agentplatform.web.controller;

import com.agentplatform.common.BizErrorCode;
import com.agentplatform.common.BizException;
import com.agentplatform.common.Result;
import com.agentplatform.runtime.audit.SystemPromptAuditMiddleware;
import com.agentplatform.runtime.chat.SessionQueryService;
import com.agentplatform.runtime.skill.SkillService;
import com.agentplatform.web.CurrentUser;
import com.agentplatform.web.dto.SkillConsistencyView;
import com.agentplatform.web.dto.SkillSummaryView;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 自检接口（不是给业务页面用的，是交付验收和排查权限问题时用的）。
 *
 * <p>需求里最敏感的一条是「skill 权限」，而权限最容易出的问题是
 * 「页面上藏起来了，模型却照样能加载」。这个接口把三层事实摆在一起做 diff：
 * 列表接口 / 运行时仓库 / 真实 prompt，任何一层不一致都会直接体现在返回里。
 */
@RestController
@RequestMapping("/api/debug")
public class DebugController {

    private final SkillService skillService;
    private final SystemPromptAuditMiddleware auditMiddleware;
    private final SessionQueryService sessionQueryService;

    public DebugController(
            SkillService skillService,
            SystemPromptAuditMiddleware auditMiddleware,
            SessionQueryService sessionQueryService) {
        this.skillService = skillService;
        this.auditMiddleware = auditMiddleware;
        this.sessionQueryService = sessionQueryService;
    }

    /**
     * GET /api/debug/skill-consistency?sessionId=xxx&includePrompt=false
     *
     * <p>用法：先在该会话里发一条消息（让 prompt 快照落进内存），再调这个接口。
     * {@code consistent=true} 且 {@code leakedInPrompt} 为空即通过。
     */
    @GetMapping("/skill-consistency")
    public Result<SkillConsistencyView> skillConsistency(
            CurrentUser user,
            @RequestParam String sessionId,
            @RequestParam(defaultValue = "false") boolean includePrompt) {
        String sid = sessionId == null ? "" : sessionId.trim();
        if (sid.isEmpty()) {
            throw new BizException(BizErrorCode.INVALID_REQUEST, "sessionId 不能为空");
        }
        if (!sessionQueryService.exists(user.userId(), sid)) {
            throw new BizException(
                    BizErrorCode.SESSION_NOT_FOUND,
                    "会话 " + sid + " 还不存在或不属于你 —— 先发一条消息再来自检");
        }

        List<SkillSummaryView> pageViews = skillService.list(user.userId(), null);
        List<String> page = new ArrayList<>();
        for (SkillSummaryView view : pageViews) {
            page.add(view.name());
        }
        page.sort(String::compareTo);
        List<String> runtime = skillService.runtimeVisibleSkillNames(user.userId());

        SystemPromptAuditMiddleware.Snapshot snapshot = auditMiddleware.lastSnapshot(user.userId(), sid);
        List<String> prompt = snapshot == null ? List.of() : snapshot.skillNames();
        Integer promptChars = snapshot == null ? null : snapshot.promptChars();
        String capturedAt =
                snapshot == null
                        ? null
                        : DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(
                                Instant.ofEpochMilli(snapshot.capturedAt())
                                        .atZone(ZoneId.systemDefault())
                                        .toLocalDateTime());

        List<String> leaked = diff(prompt, runtime);
        List<String> missing = diff(runtime, prompt);
        boolean layersMatch = page.equals(runtime);
        boolean consistent = layersMatch && leaked.isEmpty() && missing.isEmpty() && snapshot != null;

        String note;
        boolean staleSnapshot = snapshot != null && latestSkillChange(pageViews) > snapshot.capturedAt();
        if (snapshot == null) {
            note = "还没抓到该会话的 prompt 快照（服务重启后内存清空也算），请先在这个会话里发一条消息";
        } else if (!layersMatch) {
            note = "列表接口与运行时仓库结果不一致 —— 判权逻辑被绕过了，需要查";
        } else if (!leaked.isEmpty()) {
            note = "越权：模型看到了不该看到的技能 " + leaked;
        } else if (!missing.isEmpty() && staleSnapshot) {
            note = "快照偏旧：技能是在 " + capturedAt + " 之后新建或改动的，prompt 里还没带上属正常，"
                    + "在本会话再发一条消息即可复核 " + missing;
        } else if (!missing.isEmpty()) {
            note = "缺失：已放行但没注入 prompt " + missing;
        } else {
            note = "一致：页面可见 = 运行时放行 = prompt 注入，共 " + runtime.size() + " 个技能";
        }

        return Result.ok(
                new SkillConsistencyView(
                        consistent,
                        user.userId(),
                        sid,
                        page,
                        runtime,
                        prompt,
                        leaked,
                        missing,
                        promptChars,
                        capturedAt,
                        note,
                        includePrompt && snapshot != null ? snapshot.prompt() : null));
    }

    /** a 里有、b 里没有 */
    private static List<String> diff(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>();
        for (String item : a) {
            if (!b.contains(item)) {
                out.add(item);
            }
        }
        return out;
    }

    /**
     * 可见技能里最近一次改动的时间（epoch 毫秒）。
     *
     * <p>用来区分「prompt 少了一个技能是真的漏注入」和「技能刚改完、快照还是上一轮的」。
     * 时间解析不了就返回 0 —— 宁可不报陈旧，也不能把不一致说成一致。
     */
    private static long latestSkillChange(List<SkillSummaryView> views) {
        long max = 0L;
        for (SkillSummaryView view : views) {
            String raw = view.updatedAt() != null ? view.updatedAt() : view.createdAt();
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                long at = LocalDateTime.parse(raw.trim())
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli();
                max = Math.max(max, at);
            } catch (Exception ignored) {
                // 时间格式不认识就当没有，交给上层按「非陈旧」处理
            }
        }
        return max;
    }
}
