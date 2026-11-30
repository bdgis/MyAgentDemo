package com.agentplatform.runtime.chat;

import com.agentplatform.common.BizErrorCode;
import com.agentplatform.common.BizException;
import com.agentplatform.config.AgentPlatformProperties;
import com.agentplatform.persistence.entity.AttachmentEntity;
import com.agentplatform.runtime.attachment.AttachmentService;
import com.agentplatform.runtime.audit.ToolAuditService;
import com.agentplatform.runtime.tool.ToolCatalog;
import com.agentplatform.web.dto.ChatRequest;
import com.agentplatform.web.dto.ChatSendResponse;
import com.agentplatform.web.dto.PendingActionView;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.AllToolsDeniedEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockEndEvent;
import io.agentscope.core.event.ThinkingBlockStartEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.DataBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionRule;
import io.agentscope.core.state.AgentState;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 对话核心：把 HTTP 请求翻译成一次 Agent 调用，再把框架事件流转成 SSE 帧。
 *
 * <p>SSE 协议（前后端唯一契约，共 7 类帧）：
 * <pre>
 * event: token            data: {"type":"token","delta":"..."}                    逐字增量
 * event: process          data: {"type":"process","phase":"..."}                  执行过程（思考/步骤/用量）
 * event: tool_call        data: {"type":"tool_call","toolCallId","toolName","title","arguments"}
 * event: tool_result      data: {"type":"tool_result","toolCallId","toolName","state","result","denied"}
 * event: confirm_required data: {"type":"confirm_required","sessionId","pending":[...]}  风险操作等确认
 * event: done             data: {"type":"done","sessionId","text","awaitingConfirmation"}
 * event: error            data: {"type":"error","errorCode","message","retryable","sessionId"}
 * </pre>
 *
 * <p>{@code process} 的 phase：{@code step_start}（第几轮推理）、{@code thinking_*}（思考流）、
 * {@code tool_start} / {@code tool_result_start}（工具生命周期）、{@code usage}（token 与耗时）、
 * {@code iter_limit}（触达 ReAct 轮次上限）。这一帧纯展示：前端漏处理也不影响答案，
 * 会话历史里的同款时间线由 {@code agentscope_sessions} 中的 ThinkingBlock / ToolUseBlock 还原，
 * 两条路径渲染口径一致（前端 {@code index.html} 里历史走 {@code renderMessages} 合并同一轮的
 * 多条 assistant 消息，实时走 {@code handleProcess}，两者共用 {@code newProcess/upsertTool/summarize}）。
 *
 * <p>关键设计：
 * <ul>
 *   <li><b>Agent 单例</b>，会话隔离靠每次调用传 {@link RuntimeContext}，同槽位由框架串行；</li>
 *   <li><b>跨请求恢复</b>：确认后前端发第二个请求带 {@code confirmations}，
 *       框架从持久化的 {@code AgentState} 里找到 ASKING 状态继续跑，
 *       所以用户刷新页面、换个浏览器也能接着确认；</li>
 *   <li><b>真流式</b>：用 {@code streamEvents} 而非 {@code call}，
 *       官方两个 demo 都把整段回复当一个 token 帧发，这里修正为逐字增量；</li>
 *   <li><b>风险操作留痕</b>：用户在确认框上的决策和工具的执行结果都写
 *       {@code ai_operation_audit}（见 {@link ToolAuditService}），留痕失败只告警不影响对话；</li>
 *   <li><b>本地缓存不是事实来源</b>：单例 Agent 按 (userId, sessionId) 缓存状态，
 *       框架不淘汰，所以每轮调用结束（含报错和客户端断开）都释放槽位，
 *       下一轮从库里重载 —— 多实例部署下这也是唯一正确的姿势。</li>
 * </ul>
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    /** 工具结果在 SSE 里的长度上限，超出截断（完整结果仍在模型上下文里） */
    private static final int MAX_FRAME_RESULT_CHARS = 4_000;
    /** 框架给「入参分片」用的占位工具名，不是真实工具，见 {@link #realName} */
    private static final String FRAGMENT_NAME = "__fragment__";

    private final ReActAgent agent;
    private final AttachmentService attachmentService;
    private final MessageRenderer renderer;
    private final AgentPlatformProperties properties;
    private final ToolCatalog toolCatalog;
    private final ToolAuditService auditService;

    public ChatService(
            ReActAgent agent,
            AttachmentService attachmentService,
            MessageRenderer renderer,
            AgentPlatformProperties properties,
            ToolCatalog toolCatalog,
            ToolAuditService auditService) {
        this.agent = agent;
        this.attachmentService = attachmentService;
        this.renderer = renderer;
        this.properties = properties;
        this.toolCatalog = toolCatalog;
        this.auditService = auditService;
    }

    /** 会话ID：前端没传就服务端生成，保证 done 帧回传的 id 是最终生效的那个 */
    public String resolveSessionId(String sessionId) {
        return sessionId == null || sessionId.isBlank()
                ? UUID.randomUUID().toString().replace("-", "")
                : sessionId.trim();
    }

    // ------------------------------------------------------------------
    //  流式对话
    // ------------------------------------------------------------------

    public Flux<ServerSentEvent<String>> stream(String userId, ChatRequest req) {
        String sessionId = resolveSessionId(req.sessionId());
        List<Msg> inbound;
        try {
            inbound = prepare(userId, sessionId, req);
        } catch (ConfirmRequiredException e) {
            // 这不是故障，是「上一轮还在等你点确认」，用 error 帧把待确认清单回给前端重画弹窗
            releaseSlot(userId, sessionId);
            return Flux.just(
                    frame("error", errorPayload(sessionId, BizErrorCode.PENDING_CONFIRMATION_REQUIRED,
                            e.getMessage(), e.pending)),
                    frame("done", donePayload(sessionId, "", true, null)));
        } catch (BizException e) {
            releaseSlot(userId, sessionId);
            return Flux.just(
                    frame("error", errorPayload(sessionId, e.getErrorCode(), e.getMessage(), List.of())),
                    frame("done", donePayload(sessionId, "", false, e.getErrorCode().code())));
        }

        RuntimeContext ctx = RuntimeContext.builder().userId(userId).sessionId(sessionId).build();
        StreamState state = new StreamState();
        return agent.streamEvents(inbound, ctx)
                .subscribeOn(Schedulers.boundedElastic())
                .timeout(Duration.ofMillis(properties.getSseTimeoutMs()))
                .concatMap(event -> toFrames(event, state, sessionId, userId))
                .concatWith(Flux.defer(() -> Flux.just(frame("done", donePayload(sessionId, state.answer.toString(),
                        state.awaitingConfirm, null)))))
                .onErrorResume(ex -> Flux.just(
                        frame("error", errorPayload(sessionId, BizErrorCode.INTERNAL_ERROR, describe(ex), List.of())),
                        frame("done", donePayload(sessionId, state.answer.toString(), state.awaitingConfirm,
                                BizErrorCode.INTERNAL_ERROR.code()))))
                // 单例 Agent 的槽位缓存必须在每次调用结束后释放，详见 releaseSlot
                .doFinally(signal -> releaseSlot(userId, sessionId));
    }

    /**
     * 同步对话（给自动化测试和「不想处理 SSE」的调用方用）。
     *
     * <p>行为与 {@link #stream} 完全一致，只是把帧收集成一个对象返回。
     */
    public Mono<ChatSendResponse> send(String userId, ChatRequest req) {
        String sessionId = resolveSessionId(req.sessionId());
        List<ChatSendResponse.ToolCallEcho> echoes = new ArrayList<>();
        StreamState state = new StreamState();
        return Mono.fromCallable(() -> prepare(userId, sessionId, req))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(inbound -> agent.streamEvents(inbound,
                        RuntimeContext.builder().userId(userId).sessionId(sessionId).build()))
                .timeout(Duration.ofMillis(properties.getSseTimeoutMs()))
                .doOnNext(echoCollector(state, echoes, userId, sessionId))
                .collectList()
                .doFinally(signal -> releaseSlot(userId, sessionId))
                .map(events -> buildSendResponse(userId, sessionId, echoes))
                // 「上一轮还在等你确认」不是故障：和 SSE 一样回结构化 pending，
                // 否则调用方拿到的是 INTERNAL_ERROR，没法知道该弹确认框
                .onErrorResume(
                        ConfirmRequiredException.class,
                        e -> Mono.just(
                                new ChatSendResponse(
                                        sessionId,
                                        "",
                                        List.of(),
                                        e.pending,
                                        BizErrorCode.PENDING_CONFIRMATION_REQUIRED.code(),
                                        null)));
    }

    /**
     * 释放单例 Agent 里这个会话槽位的本地缓存。
     *
     * <p>{@code ReActAgent} 内部有三个按 {@code (userId, sessionId)} 增长的 Map
     * （stateCache / permissionEngineCache / slotVersions），框架自己不做淘汰，
     * 所以长期运行会把每个聊过天的会话状态都留在堆里。会话状态本身已经在
     * {@code agentscope_sessions} 里，下一次访问会重新加载，因此每轮调用结束就清掉是安全的，
     * 也是多实例部署时唯一正确的姿势（本地缓存不能当事实来源）。
     *
     * <p>取消（客户端断开）也要清，否则用户反复开关页面就会留下大量僵尸槽位。
     */
    private void releaseSlot(String userId, String sessionId) {
        try {
            agent.clearStateCache(userId, sessionId);
        } catch (Exception e) {
            log.warn("释放会话槽位失败 user={}, session={}: {}", userId, sessionId, e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    //  入参整形
    // ------------------------------------------------------------------

    /** 待确认状态下直接发消息时抛出，携带 pending 清单给前端重画弹窗 */
    private static final class ConfirmRequiredException extends RuntimeException {
        private final List<PendingActionView> pending;

        ConfirmRequiredException(String message, List<PendingActionView> pending) {
            super(message);
            this.pending = pending;
        }
    }

    /**
     * 一条确认决策的留痕载体。
     *
     * <p>先攒着、等整批校验都通过再写库，是为了让审计表里的每一行都对应一次真实发生过的决策。
     */
    private record DecisionAudit(
            ToolUseBlock toolCall, boolean approved, String reason, boolean remember, boolean byUser) {
    }

    private List<Msg> prepare(String userId, String sessionId, ChatRequest req) {
        List<ToolUseBlock> asking = askingToolCalls(userId, sessionId);
        if (req.isConfirmationTurn()) {
            return List.of(buildResumeMessage(userId, sessionId, req, asking));
        }
        if (!asking.isEmpty()) {
            List<PendingActionView> pending = asking.stream().map(renderer::toPending).toList();
            String names = pending.stream().map(PendingActionView::title).reduce((a, b) -> a + "、" + b).orElse("");
            throw new ConfirmRequiredException("有 " + pending.size() + " 个风险操作（" + names + "）正在等待你的确认，请先处理", pending);
        }
        return buildUserMessages(userId, sessionId, req);
    }

    /**
     * 普通对话消息：正文 + 文档抽取文本 + 图片数据块。
     *
     * <p>文档是「服务端抽文本拼进 prompt」，所以纯文本模型就能读，成本低、工具调用也稳定；
     * 只有图片必须走多模态，由 {@code MultimodalRoutingModel} 自动切模型。一条消息可以带多个
     * 附件：{@code Msg.content} 本来就是块列表，每个 {@link DataBlock} 都会被转成一个 content part。
     *
     * <p>拼进消息的是「给模型看的」形态，界面上不能照它显示，所以同一份内容另外以「给人看的」
     * 形态写进 {@code Msg.metadata}（见 {@link UserMessageDisplay}）——历史回放和刚发出去时
     * 才会是同一个样子。
     */
    private List<Msg> buildUserMessages(String userId, String sessionId, ChatRequest req) {
        String text = req.normalizedMessage();
        List<AttachmentEntity> attachments =
                attachmentService.loadForChat(userId, sessionId, req.attachmentIds());
        List<ContentBlock> blocks = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        List<UserMessageDisplay.AttachmentRef> refs = new ArrayList<>();

        List<AttachmentEntity> images = new ArrayList<>();
        for (AttachmentEntity attachment : attachments) {
            // 只按文件名/MIME 判定：字节是按需懒加载的，这里拿不到 binaryContent
            String mediaType = attachmentService.imageMediaTypeOf(attachment);
            boolean isImage = mediaType != null;
            // 附件清单按用户选择的顺序记，downloadable 取决于库里是否真的留有原始字节
            refs.add(
                    new UserMessageDisplay.AttachmentRef(
                            attachment.getAttachmentId(),
                            attachment.getFileName(),
                            attachment.getSizeBytes(),
                            isImage,
                            attachment.isHasBinary()));
            if (isImage) {
                images.add(attachment);
                continue;
            }
            if (attachment.getTextContent() != null && !attachment.getTextContent().isBlank()) {
                body.append("\n【附件：")
                        .append(attachment.getFileName())
                        .append("｜共抽取 ")
                        .append(attachment.getTextContent().length())
                        .append(" 字")
                        .append(attachment.isTextTruncated() ? "，超出上限已截断，后续内容未提供" : "")
                        .append("】\n<<<ATTACHMENT_START\n")
                        .append(attachment.getTextContent())
                        .append("\nATTACHMENT_END>>>\n");
            }
        }

        boolean visionEnabled = properties.getDashscope().isVisionEnabled();
        for (AttachmentEntity image : images) {
            if (!visionEnabled) {
                body.append("\n【附件：").append(image.getFileName()).append("｜图片，但当前服务未开启图片理解，未送入模型】\n");
                continue;
            }
            String base64 = attachmentService.imageBase64(image.getAttachmentId());
            if (base64 == null) {
                body.append("\n【附件：").append(image.getFileName())
                        .append("｜图片，但库里没有保留原始文件（历史数据），未送入模型】\n");
                continue;
            }
            blocks.add(
                    DataBlock.builder()
                            .source(
                                    Base64Source.builder()
                                            .data(base64)
                                            .mediaType(attachmentService.imageMediaTypeOf(image))
                                            .build())
                            .name(image.getFileName())
                            .build());
            body.append("\n【附件：").append(image.getFileName()).append("｜图片，见随消息附上的原图】\n");
        }

        // merged 给模型，text/refs 给人：只传文件没打字时界面上就只有一个附件条，不多说话
        String userText = text.isBlank() ? (body.isEmpty() ? "" : "请阅读我上传的文件并等待我的问题。") : text;
        String merged = userText + body;
        if (merged.isBlank()) {
            throw new BizException(BizErrorCode.INTERNAL_ERROR, "消息内容和附件都是空的，无法发送");
        }
        blocks.add(0, TextBlock.builder().text(merged).build());
        return List.of(
                Msg.builder()
                        .role(MsgRole.USER)
                        .name(userId)
                        .content(blocks)
                        .metadata(UserMessageDisplay.metadataValue(text, refs))
                        .build());
    }

    /**
     * 确认回执消息。
     *
     * <p>框架要求「必须用同一次调用里的 {@link ToolUseBlock}」，所以这里不是前端传什么就用什么：
     * 先按 toolCallId 从持久化状态里捞回原始 ToolUseBlock，再拼 {@link io.agentscope.core.event.ConfirmResult}。
     * 前端漏答的项一律按「拒绝」补齐——宁可让模型少做一步，也不能默认放行。
     */
    private Msg buildResumeMessage(String userId, String sessionId, ChatRequest req, List<ToolUseBlock> asking) {
        if (asking.isEmpty()) {
            throw new BizException(
                    BizErrorCode.CONFIRMATION_NOT_MATCHED, "当前会话没有等待确认的操作，请直接发送新消息");
        }
        Map<String, ChatRequest.ConfirmDecision> decisions = new LinkedHashMap<>();
        for (ChatRequest.ConfirmDecision d : req.confirmations()) {
            if (d != null && d.toolCallId() != null) {
                decisions.put(d.toolCallId(), d);
            }
        }
        List<io.agentscope.core.event.ConfirmResult> results = new ArrayList<>();
        List<DecisionAudit> audits = new ArrayList<>();
        List<String> remembered = new ArrayList<>();
        for (ToolUseBlock toolCall : asking) {
            ChatRequest.ConfirmDecision decision = decisions.remove(toolCall.getId());
            if (decision == null) {
                results.add(new io.agentscope.core.event.ConfirmResult(
                        false, toolCall, null, "用户未对该操作作出选择，系统按拒绝处理"));
                audits.add(new DecisionAudit(toolCall, false, "前端未提交该项决策，系统按拒绝处理", false, false));
                continue;
            }
            List<PermissionRule> rules =
                    decision.shouldRemember()
                            ? List.of(new PermissionRule(
                                    toolCall.getName(), null, PermissionBehavior.ALLOW, "user-approved"))
                            : null;
            if (decision.shouldRemember() && !remembered.contains(toolCall.getName())) {
                remembered.add(toolCall.getName());
            }
            String reason = decision.approved()
                    ? null
                    : (decision.reason() == null || decision.reason().isBlank() ? "用户拒绝" : decision.reason());
            results.add(new io.agentscope.core.event.ConfirmResult(
                    decision.approved(), toolCall, rules, reason));
            audits.add(new DecisionAudit(toolCall, decision.approved(), reason,
                    decision.shouldRemember(), true));
        }
        if (!decisions.isEmpty()) {
            throw new BizException(
                    BizErrorCode.CONFIRMATION_NOT_MATCHED,
                    "确认项已失效：" + String.join(", ", decisions.keySet()));
        }
        if (!remembered.isEmpty()) {
            applyRememberedRules(userId, sessionId, remembered);
        }
        // 到这里请求才是被真正接受的，留痕放在校验之后，避免写出「有决策但没执行」的假记录
        for (DecisionAudit audit : audits) {
            auditService.recordDecision(userId, sessionId, audit.toolCall(), audit.approved(),
                    audit.reason(), audit.remember(), audit.byUser());
        }
        Map<String, Object> metadata = new HashMap<>();
        metadata.put(Msg.METADATA_CONFIRM_RESULTS, results);
        String text = req.normalizedMessage().isEmpty()
                ? (results.stream().anyMatch(io.agentscope.core.event.ConfirmResult::isConfirmed)
                        ? "已确认"
                        : "已拒绝")
                : req.normalizedMessage();
        return Msg.builder().role(MsgRole.USER).name("user").textContent(text).metadata(metadata).build();
    }

    /**
     * 落地「同类操作本会话内不再询问」。
     *
     * <p>不能只靠 {@code ConfirmResult} 自带的 rules：框架的判定顺序是 deny → ask → allow，
     * ASK 规则命中就短路了，单加一条 ALLOW 盖不住平台策略里的 ASK；而且框架只把规则加进
     * 进程内的 {@code PermissionEngine} 副本，不会写回 {@code AgentState}，重启即失效。
     *
     * <p>所以这里以「会话当前已持久化的上下文」为基准重建一份：把这些工具的 ASK 规则摘掉、
     * 改挂一条 {@code user-approved} 的 ALLOW 规则，再交给
     * {@code ReActAgent.replacePermissionContext} —— 它会同步刷新引擎并保存状态。
     */
    private void applyRememberedRules(String userId, String sessionId, List<String> toolNames) {
        PermissionContextState current = agent.getAgentState(userId, sessionId).getPermissionContext();
        PermissionContextState.Builder builder = PermissionContextState.builder().mode(current.getMode());
        current.getWorkingDirectories().forEach(builder::addWorkingDirectory);
        current.getAllowRules().forEach((tool, rules) -> rules.forEach(rule -> builder.addAllowRule(tool, rule)));
        current.getDenyRules().forEach((tool, rules) -> rules.forEach(rule -> builder.addDenyRule(tool, rule)));
        current.getAskRules().forEach((tool, rules) -> {
            if (!toolNames.contains(tool)) {
                rules.forEach(rule -> builder.addAskRule(tool, rule));
            }
        });
        for (String tool : toolNames) {
            builder.addAllowRule(tool, new PermissionRule(tool, null, PermissionBehavior.ALLOW, "user-approved"));
        }
        agent.replacePermissionContext(userId, sessionId, builder.build());
        log.info("会话 {} 记住「以后都允许」：{}", sessionId, toolNames);
    }

    /** 会话上真正待确认的工具调用；口径唯一，见 {@link MessageRenderer#awaitingConfirmation} */
    private List<ToolUseBlock> askingToolCalls(String userId, String sessionId) {
        return renderer.awaitingConfirmation(contextOf(userId, sessionId));
    }

    private List<Msg> contextOf(String userId, String sessionId) {
        try {
            AgentState state = agent.getAgentState(userId, sessionId);
            return state == null || state.getContext() == null ? List.of() : state.getContext();
        } catch (Exception e) {
            log.warn("读取会话上下文失败 user={}, session={}: {}", userId, sessionId, e.getMessage());
            return List.of();
        }
    }

    // ------------------------------------------------------------------
    //  事件流 → SSE 帧
    // ------------------------------------------------------------------

    /** 单次调用的中间状态：累加工具入参/结果，收集最终文本，并给过程时间线记轮次与用量 */
    private static final class StreamState {
        private final StringBuilder answer = new StringBuilder();
        private final Map<String, ToolCallBuffer> buffers = new LinkedHashMap<>();
        /** ReAct 推理轮次：一次模型调用算一轮 */
        private int iteration;
        /** 到当前为止累计的 token，用来给过程时间线一个总量收尾 */
        private int totalInputTokens;
        private int totalOutputTokens;
        private boolean awaitingConfirm;
        private String finalText;
    }

    private static final class ToolCallBuffer {
        private String toolName;
        private final StringBuilder args = new StringBuilder();
        private final StringBuilder result = new StringBuilder();
    }

    private Flux<ServerSentEvent<String>> toFrames(
            AgentEvent event, StreamState state, String sessionId, String userId) {
        List<ServerSentEvent<String>> frames = new ArrayList<>();
        // ---- 执行过程：轮次 / 思考流 / 工具生命周期 / token 用量 ----
        if (event instanceof ModelCallStartEvent) {
            state.iteration++;
            frames.add(process("phase", "step_start", "iteration", state.iteration));
        } else if (event instanceof ModelCallEndEvent modelEnd) {
            ChatUsage usage = modelEnd.getUsage();
            if (usage != null) {
                state.totalInputTokens += Math.max(usage.getInputTokens(), 0);
                state.totalOutputTokens += Math.max(usage.getOutputTokens(), 0);
            }
            frames.add(
                    process(
                            "phase", "usage",
                            "iteration", state.iteration,
                            "inputTokens", usage == null ? 0 : Math.max(usage.getInputTokens(), 0),
                            "outputTokens", usage == null ? 0 : Math.max(usage.getOutputTokens(), 0),
                            "reasoningTokens", usage == null ? 0 : Math.max(usage.getReasoningTokens(), 0),
                            "elapsedMs", usage == null ? 0L : Math.round(usage.getTime() * 1000),
                            "totalInputTokens", state.totalInputTokens,
                            "totalOutputTokens", state.totalOutputTokens));
        } else if (event instanceof ThinkingBlockStartEvent thinkingStart) {
            frames.add(
                    process(
                            "phase", "thinking_start",
                            "iteration", state.iteration,
                            "blockId", thinkingStart.getBlockId()));
        } else if (event instanceof ThinkingBlockDeltaEvent thinkingDelta) {
            // 框架按模型分片给出增量，这里原样透出，前端自己往同一段思考后面追加
            if (!state.awaitingConfirm
                    && thinkingDelta.getDelta() != null
                    && !thinkingDelta.getDelta().isEmpty()) {
                frames.add(
                        process(
                                "phase", "thinking_delta",
                                "iteration", state.iteration,
                                "blockId", thinkingDelta.getBlockId(),
                                "delta", thinkingDelta.getDelta()));
            }
        } else if (event instanceof ThinkingBlockEndEvent thinkingEnd) {
            frames.add(process("phase", "thinking_end", "blockId", thinkingEnd.getBlockId()));
        } else if (event instanceof ToolCallStartEvent toolStart) {
            ToolCallBuffer buffer = buffer(state, toolStart.getToolCallId(), toolStart.getToolCallName());
            frames.add(
                    process(
                            "phase", "tool_start",
                            "toolCallId", toolStart.getToolCallId(),
                            "toolName", buffer.toolName,
                            "title", titleOf(buffer.toolName)));
        } else if (event instanceof ToolResultStartEvent resultStart) {
            ToolCallBuffer buffer = buffer(state, resultStart.getToolCallId(), resultStart.getToolCallName());
            frames.add(
                    process(
                            "phase", "tool_result_start",
                            "toolCallId", resultStart.getToolCallId(),
                            "toolName", buffer.toolName,
                            "title", titleOf(buffer.toolName)));
        } else if (event instanceof ExceedMaxItersEvent exceed) {
            frames.add(
                    process(
                            "phase", "iter_limit",
                            "iteration", exceed.getCurrentIter(),
                            "maxIters", exceed.getMaxIters()));
        } else if (event instanceof TextBlockDeltaEvent delta) {
            if (!state.awaitingConfirm && delta.getDelta() != null) {
                state.answer.append(delta.getDelta());
                frames.add(frame("token", Map.of("type", "token", "delta", delta.getDelta())));
            }
        } else if (event instanceof ToolCallDeltaEvent tcDelta) {
            buffer(state, tcDelta.getToolCallId(), tcDelta.getToolCallName()).args
                    .append(tcDelta.getDelta() == null ? "" : tcDelta.getDelta());
        } else if (event instanceof ToolCallEndEvent tcEnd) {
            ToolCallBuffer buffer = buffer(state, tcEnd.getToolCallId(), tcEnd.getToolCallName());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "tool_call");
            payload.put("toolCallId", tcEnd.getToolCallId());
            payload.put("toolName", buffer.toolName);
            payload.put("title", titleOf(buffer.toolName));
            payload.put("arguments", parseArguments(buffer.args.toString()));
            frames.add(frame("tool_call", payload));
        } else if (event instanceof ToolResultTextDeltaEvent resDelta) {
            buffer(state, resDelta.getToolCallId(), resDelta.getToolCallName()).result
                    .append(resDelta.getDelta() == null ? "" : resDelta.getDelta());
        } else if (event instanceof ToolResultEndEvent resEnd) {
            ToolCallBuffer buffer = buffer(state, resEnd.getToolCallId(), resEnd.getToolCallName());
            boolean denied = resEnd.getState() == ToolResultState.DENIED;
            String outcome = resEnd.getState() == null ? "UNKNOWN" : resEnd.getState().getValue();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "tool_result");
            payload.put("toolCallId", resEnd.getToolCallId());
            payload.put("toolName", buffer.toolName);
            payload.put("state", outcome);
            payload.put("denied", denied);
            payload.put("result", truncate(buffer.result.toString()));
            frames.add(frame("tool_result", payload));
            auditService.recordOutcome(userId, sessionId, resEnd.getToolCallId(), buffer.toolName,
                    buffer.args.toString(), outcome, buffer.result.toString());
        } else if (event instanceof RequireUserConfirmEvent confirm) {
            state.awaitingConfirm = true;
            List<PendingActionView> pending = confirm.getToolCalls().stream().map(renderer::toPending).toList();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "confirm_required");
            payload.put("sessionId", sessionId);
            payload.put("replyId", confirm.getReplyId());
            payload.put("pending", pending);
            frames.add(frame("confirm_required", payload));
        } else if (event instanceof AllToolsDeniedEvent deniedEvent) {
            for (ToolUseBlock use : deniedEvent.getDeniedToolCalls()) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("type", "tool_result");
                payload.put("toolCallId", use.getId());
                payload.put("toolName", use.getName());
                payload.put("state", "denied");
                payload.put("denied", true);
                payload.put("result", "用户拒绝了该操作");
                frames.add(frame("tool_result", payload));
                // 这条路径没有 ToolResultEndEvent，留痕必须在这里补，否则「全拒」查无记录
                auditService.recordOutcome(userId, sessionId, use.getId(), use.getName(),
                        String.valueOf(use.getInput()), "denied", "用户拒绝了该操作");
            }
        } else if (event instanceof AgentResultEvent resultEvent) {
            Msg result = resultEvent.getResult();
            if (result != null) {
                state.finalText = result.getTextContent();
                state.awaitingConfirm =
                        result.getGenerateReason() == io.agentscope.core.message.GenerateReason.PERMISSION_ASKING
                                || state.awaitingConfirm;
                // 没收到过任何增量（非流式模型/一次性返回）时，用最终结果补一次 token，
                // 否则前端会看到空白回复
                if (state.answer.length() == 0 && state.finalText != null && !state.finalText.isEmpty()
                        && !state.awaitingConfirm) {
                    state.answer.append(state.finalText);
                    frames.add(frame("token", Map.of("type", "token", "delta", state.finalText)));
                }
            }
        }
        return Flux.fromIterable(frames);
    }

    private ToolCallBuffer buffer(StreamState state, String toolCallId, String toolName) {
        ToolCallBuffer buffer = state.buffers.computeIfAbsent(
                toolCallId == null ? toolName : toolCallId,
                id -> new ToolCallBuffer());
        buffer.toolName = realName(buffer.toolName, toolName);
        return buffer;
    }

    /**
     * 工具名取值：真名优先。
     *
     * <p>框架用 {@code __fragment__} 标记「这只是入参分片、不是新工具调用」，
     * 确认恢复后的事件里名字常常就是它，直接透出会变成 {@code 🔧 __fragment__}。
     */
    private static String realName(String current, String incoming) {
        if (incoming == null || FRAGMENT_NAME.equals(incoming)) {
            return current;
        }
        if (current == null || FRAGMENT_NAME.equals(current)) {
            return incoming;
        }
        return current;
    }

    /**
     * 同步路径的事件收集器：除了拼 {@code toolCalls} 回显，还要承担留痕。
     *
     * <p>之所以和 {@link #toFrames} 各写一份：{@code send} 不产出 SSE 帧，但审计不能因为
     * 换了个入口就漏记——留痕是安全要求，不是展示需求。
     */
    private java.util.function.Consumer<AgentEvent> echoCollector(
            StreamState state, List<ChatSendResponse.ToolCallEcho> echoes, String userId, String sessionId) {
        return event -> {
            if (event instanceof ToolCallDeltaEvent tcDelta) {
                buffer(state, tcDelta.getToolCallId(), tcDelta.getToolCallName()).args
                        .append(tcDelta.getDelta() == null ? "" : tcDelta.getDelta());
            } else if (event instanceof ToolResultTextDeltaEvent resDelta) {
                buffer(state, resDelta.getToolCallId(), resDelta.getToolCallName()).result
                        .append(resDelta.getDelta() == null ? "" : resDelta.getDelta());
            } else if (event instanceof ToolResultEndEvent resEnd) {
                ToolCallBuffer b = buffer(state, resEnd.getToolCallId(), resEnd.getToolCallName());
                String outcome = resEnd.getState() == null ? "UNKNOWN" : resEnd.getState().getValue();
                echoes.add(new ChatSendResponse.ToolCallEcho(
                        resEnd.getToolCallId(),
                        b.toolName,
                        titleOf(b.toolName),
                        outcome));
                auditService.recordOutcome(userId, sessionId, resEnd.getToolCallId(), b.toolName,
                        b.args.toString(), outcome, b.result.toString());
            } else if (event instanceof AllToolsDeniedEvent deniedEvent) {
                for (ToolUseBlock use : deniedEvent.getDeniedToolCalls()) {
                    echoes.add(new ChatSendResponse.ToolCallEcho(
                            use.getId(), use.getName(), titleOf(use.getName()), "denied"));
                    auditService.recordOutcome(userId, sessionId, use.getId(), use.getName(),
                            String.valueOf(use.getInput()), "denied", "用户拒绝了该操作");
                }
            }
        };
    }

    private ChatSendResponse buildSendResponse(String userId, String sessionId, List<ChatSendResponse.ToolCallEcho> echoes) {
        List<Msg> context = contextOf(userId, sessionId);
        List<PendingActionView> pending = renderer.pendingActions(context);
        String text = "";
        for (int i = context.size() - 1; i >= 0; i--) {
            Msg msg = context.get(i);
            if (msg != null && msg.getRole() == MsgRole.ASSISTANT
                    && msg.getTextContent() != null && !msg.getTextContent().isBlank()) {
                text = msg.getTextContent();
                break;
            }
        }
        return new ChatSendResponse(sessionId, text, echoes, pending, pending.isEmpty() ? null
                : BizErrorCode.PENDING_CONFIRMATION_REQUIRED.code(), null);
    }

    // ------------------------------------------------------------------
    //  帧组装
    // ------------------------------------------------------------------

    private Map<String, Object> donePayload(String sessionId, String text, boolean awaitingConfirmation, String errorCode) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "done");
        payload.put("sessionId", sessionId);
        payload.put("text", text == null ? "" : text);
        payload.put("awaitingConfirmation", awaitingConfirmation);
        payload.put("errorCode", errorCode);
        return payload;
    }

    private Map<String, Object> errorPayload(
            String sessionId, BizErrorCode code, String message, List<PendingActionView> pending) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "error");
        payload.put("errorCode", code.code());
        payload.put("message", message == null ? code.defaultMessage() : message);
        payload.put("retryable", code.retryable());
        payload.put("sessionId", sessionId);
        if (pending != null && !pending.isEmpty()) {
            payload.put("pending", pending);
        }
        return payload;
    }

    /**
     * 执行过程帧。参数按 {@code key, value, key, value…} 交替传入，值为 null 的键直接丢掉，
     * 免得前端拿到一堆 {@code null} 还要判空。
     */
    private ServerSentEvent<String> process(Object... keyValues) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "process");
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            if (keyValues[i] != null && keyValues[i + 1] != null) {
                payload.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
            }
        }
        return frame("process", payload);
    }

    private ServerSentEvent<String> frame(String eventType, Object payload) {
        String json;
        try {
            json = JSON.writeValueAsString(payload);
        } catch (Exception e) {
            // 序列化失败也不能让流断掉，退化成只带事件名的帧
            log.warn("SSE 序列化失败 type={}: {}", eventType, e.getMessage());
            json = "{\"type\":\"" + eventType + "\"}";
        }
        return ServerSentEvent.<String>builder().event(eventType).data(json).build();
    }

    private String titleOf(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            // 事件里还没带出工具名（极少数分片场景），给个通用标题，不能让一帧展示把整轮问话打挂
            return "工具调用";
        }
        return toolCatalog.viewOf(toolName).title();
    }

    /** 流式回来的入参是分片 JSON 字符串，拼完再解析成对象给前端 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArguments(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            return JSON.readValue(raw, Map.class);
        } catch (Exception e) {
            return Map.of("raw", raw);
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > MAX_FRAME_RESULT_CHARS
                ? value.substring(0, MAX_FRAME_RESULT_CHARS) + "…（已截断，完整结果见会话历史）"
                : value;
    }

    private static String describe(Throwable ex) {
        String msg = Optional.ofNullable(ex.getMessage()).orElse(ex.getClass().getSimpleName());
        return msg.length() > 500 ? msg.substring(0, 500) + "…" : msg;
    }

    /** SSE 端点固定的 produces，控制器直接引用，避免两处写死 */
    public static final String SSE_MEDIA = MediaType.TEXT_EVENT_STREAM_VALUE;
}
