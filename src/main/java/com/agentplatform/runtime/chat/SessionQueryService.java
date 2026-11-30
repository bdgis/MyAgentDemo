package com.agentplatform.runtime.chat;

import com.agentplatform.common.BizErrorCode;
import com.agentplatform.common.BizException;
import com.agentplatform.runtime.attachment.AttachmentService;
import com.agentplatform.runtime.audit.ToolAuditService;
import com.agentplatform.runtime.skill.SkillService;
import com.agentplatform.web.dto.AttachmentView;
import com.agentplatform.web.dto.ChatMessageView;
import com.agentplatform.web.dto.PendingActionView;
import com.agentplatform.web.dto.SessionDetailView;
import com.agentplatform.web.dto.SessionSummaryView;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 历史会话查询：列表 / 详情 / 删除 / 清空。
 *
 * <p><b>没有会话表</b>：会话就是框架 {@code agentscope_sessions} 里的一个
 * {@code (userId, sessionId)} 槽位。列表用 {@link AgentStateStore#listSessionIds(String)}，
 * 标题和最后活跃时间从 {@link AgentState#getContext()} 里的消息派生。
 * 好处是不存在「会话元数据」与「实际对话」两套数据不同步的问题；
 * 代价是列表要按会话读一次状态，所以这里用 limit 控制返回条数。
 */
@Service
public class SessionQueryService {

    private static final Logger log = LoggerFactory.getLogger(SessionQueryService.class);
    private static final int TITLE_MAX_CHARS = 30;
    /** 一次最多返回多少个会话，超过就让用户翻页/搜索，避免打开页面时把全量状态捞进内存 */
    public static final int DEFAULT_LIMIT = 50;

    private final ReActAgent agent;
    private final AgentStateStore stateStore;
    private final MessageRenderer renderer;
    private final AttachmentService attachmentService;
    private final SkillService skillService;
    private final ToolAuditService auditService;

    public SessionQueryService(
            ReActAgent agent,
            AgentStateStore stateStore,
            MessageRenderer renderer,
            AttachmentService attachmentService,
            SkillService skillService,
            ToolAuditService auditService) {
        this.agent = agent;
        this.stateStore = stateStore;
        this.renderer = renderer;
        this.attachmentService = attachmentService;
        this.skillService = skillService;
        this.auditService = auditService;
    }

    /** 该用户的历史会话，按最后活跃时间倒序 */
    public List<SessionSummaryView> list(String userId, int limit) {
        int capped = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, 200);
        List<SessionSummaryView> views = new ArrayList<>();
        for (String sessionId : stateStore.listSessionIds(userId)) {
            Optional<AgentState> state = load(userId, sessionId);
            List<Msg> context = state.map(AgentState::getContext).orElseGet(List::of);
            List<PendingActionView> pending = renderer.pendingActions(context);
            views.add(
                    new SessionSummaryView(
                            sessionId,
                            deriveTitle(context),
                            lastActiveAt(context),
                            // 用渲染后的条数：工具调用这类消息会并进助手气泡，
                            // 侧栏的「N 条」和点进去看到的消息数得是同一个口径
                            renderer.toConversation(context).size(),
                            pending));
        }
        views.sort(
                Comparator.comparing(
                                (SessionSummaryView v) -> v.lastActiveAt() == null ? "" : v.lastActiveAt())
                        .reversed());
        return views.size() > capped ? views.subList(0, capped) : views;
    }

    /** 会话详情：消息 + 附件 + 待确认 + 当前可见技能（前端一次拉齐，少几次往返） */
    public SessionDetailView detail(String userId, String sessionId) {
        Optional<AgentState> state = load(userId, sessionId);
        List<Msg> context = state.map(AgentState::getContext).orElseGet(List::of);
        List<ChatMessageView> messages = renderer.toConversation(context);
        List<AttachmentView> attachments = attachmentService.listBySession(userId, sessionId);
        List<PendingActionView> pending = renderer.pendingActions(context);
        return new SessionDetailView(
                sessionId,
                deriveTitle(context),
                lastActiveAt(context),
                messages,
                attachments,
                pending,
                skillService.runtimeVisibleSkillNames(userId));
    }

    /** 会话是否属于该用户（用于发消息前的轻量校验） */
    public boolean exists(String userId, String sessionId) {
        return stateStore.exists(userId, sessionId);
    }

    /**
     * 彻底删除会话。
     *
     * <p>三处都要清，少一处就是脏数据：
     * <ol>
     *   <li>框架状态行（{@code agentscope_sessions}）；</li>
     *   <li>本项目的附属行（{@code ai_attachment}、{@code ai_operation_audit}）；</li>
     *   <li>单例 Agent 里这个槽位的本地缓存 —— 框架的 stateCache / permissionEngineCache /
     *       slotVersions 自己不会淘汰，删会话时不释放就成了永远拿不到的僵尸条目。</li>
     * </ol>
     */
    public void delete(String userId, String sessionId) {
        if (!stateStore.exists(userId, sessionId)) {
            throw new BizException(BizErrorCode.SESSION_NOT_FOUND);
        }
        stateStore.delete(userId, sessionId);
        int removed = attachmentService.deleteBySession(userId, sessionId);
        int auditRemoved = auditService.deleteBySession(userId, sessionId);
        agent.clearStateCache(userId, sessionId);
        log.info(
                "Session deleted: user={}, session={}, attachmentsRemoved={}, auditRemoved={}",
                userId,
                sessionId,
                removed,
                auditRemoved);
    }

    /** 清空上下文但保留会话身份（对应前端的「就地重开一轮」） */
    public void clearContext(String userId, String sessionId) {
        agent.clearContext(userId, sessionId);
        log.info("Session context cleared: user={}, session={}", userId, sessionId);
    }

    private Optional<AgentState> load(String userId, String sessionId) {
        try {
            return stateStore.get(userId, sessionId, "agent_state", AgentState.class);
        } catch (Exception e) {
            // 单条状态损坏（例如旧版本字段不兼容）不应该让整个会话列表打不开
            log.warn("读取会话状态失败 user={}, session={}: {}", userId, sessionId, e.getMessage());
            return Optional.empty();
        }
    }

    /** 标题取首条用户消息；附件正文块不算标题素材 */
    private String deriveTitle(List<Msg> context) {
        for (Msg msg : context) {
            if (msg != null && msg.getRole() == MsgRole.USER) {
                String text = firstLine(msg.getTextContent());
                if (text != null && !text.isBlank()) {
                    return text.length() > TITLE_MAX_CHARS ? text.substring(0, TITLE_MAX_CHARS) + "…" : text;
                }
            }
        }
        return "新会话";
    }

    private String lastActiveAt(List<Msg> context) {
        String latest = null;
        for (Msg msg : context) {
            String ts = msg == null ? null : msg.getTimestamp();
            if (ts != null && (latest == null || ts.compareTo(latest) > 0)) {
                latest = ts;
            }
        }
        return latest;
    }

    /** 附件正文是整块拼在用户消息里的，标题只要第一行；带「【附件】」前缀的行直接跳过 */
    private String firstLine(String text) {
        if (text == null) {
            return null;
        }
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("【附件") || t.startsWith("<<<") || t.startsWith(">>>")) {
                continue;
            }
            return t;
        }
        return text.trim();
    }
}
