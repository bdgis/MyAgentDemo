package com.agentplatform.runtime.chat;

import com.agentplatform.runtime.tool.ToolCatalog;
import com.agentplatform.web.dto.AttachmentView;
import com.agentplatform.web.dto.ChatMessageView;
import com.agentplatform.web.dto.PendingActionView;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 把框架的 {@link Msg} 还原成前端能渲染的结构，供「历史会话」和「待确认」两处复用。
 *
 * <p>为什么单独一个类：历史渲染有两个入口（会话详情接口、确认帧组装），
 * 两处口径必须一样，否则同一个工具调用在两个地方显示不同。
 */
@Component
public class MessageRenderer {

    /** 工具结果太长会把历史接口撑爆，这里按字符截断（模型侧不受影响，那是框架管的） */
    private static final int MAX_RESULT_CHARS = 2_000;

    /** 工具展示信息的唯一来源，和权限引擎、SSE 帧共用同一份事实 */
    private final ToolCatalog toolCatalog;

    public MessageRenderer(ToolCatalog toolCatalog) {
        this.toolCatalog = toolCatalog;
    }

    /** 单条消息转视图；tool 角色的消息会被并入它对应的 assistant 消息，这里返回 null 表示跳过 */
    public ChatMessageView toView(Msg msg, Map<String, ToolResultBlock> resultsByCallId) {
        if (msg == null || msg.getRole() == null) {
            return null;
        }
        if (msg.getRole() == MsgRole.TOOL) {
            return null;
        }
        // 用户消息显示「他真正打的字 + 附件」，助手消息的过程内容按块顺序还原成时间线
        String text = msg.getTextContent();
        List<ChatMessageView.AttachmentRefView> attachments = List.of();
        List<ChatMessageView.StepView> steps = new ArrayList<>();
        boolean awaiting = false;
        if (msg.getRole() == MsgRole.USER) {
            Optional<UserMessageDisplay.Display> display = UserMessageDisplay.from(msg);
            if (display.isPresent()) {
                text = display.get().text();
                attachments = display.get().attachments().stream().map(this::toAttachmentView).toList();
            } else {
                // 这套机制上线之前入库的消息没有展示数据，只能按注入标记剥
                text = UserMessageDisplay.stripInjected(text);
            }
        } else if (msg.getRole() == MsgRole.ASSISTANT) {
            for (ContentBlock block : msg.getContent()) {
                if (block instanceof ThinkingBlock thinking) {
                    String body = thinking.getThinking();
                    if (body != null && !body.isBlank()) {
                        steps.add(new ChatMessageView.StepView("thinking", body, null));
                    }
                } else if (block instanceof ToolUseBlock use) {
                    ToolResultBlock result = resultsByCallId.get(use.getId());
                    // 与 awaitingConfirmation 同口径：已经有结果的 ASKING 不再算「等待确认」
                    boolean asking = use.getState() == ToolCallState.ASKING && result == null;
                    awaiting = awaiting || asking;
                    steps.add(
                            new ChatMessageView.StepView(
                                    "tool", null, toToolCallView(use, result, asking)));
                }
            }
        }
        return new ChatMessageView(
                msg.getRole().name().toLowerCase(),
                text,
                attachments,
                steps,
                msg.getTimestamp(),
                awaiting);
    }

    /**
     * 附件引用转视图。
     *
     * <p>{@code downloadable} 是发送那一刻记下的快照（当时库里有没有留原始字节），
     * 地址则始终按当前规则给出：附件后来被删掉的话，点下载会拿到明确的「附件不存在」，
     * 比历史消息里凭空少一个按钮更好解释。
     */
    private ChatMessageView.AttachmentRefView toAttachmentView(UserMessageDisplay.AttachmentRef ref) {
        return new ChatMessageView.AttachmentRefView(
                ref.attachmentId(),
                ref.fileName(),
                ref.sizeBytes(),
                AttachmentView.humanSize(ref.sizeBytes()),
                ref.image(),
                ref.downloadable(),
                ref.attachmentId() == null
                        ? null
                        : "/api/attachments/" + ref.attachmentId() + "/raw?download=true");
    }

    /** 整个上下文转历史消息列表（框架把工具结果作为独立 TOOL 消息存着，这里先建索引再合并展示） */
    public List<ChatMessageView> toConversation(List<Msg> context) {
        Map<String, ToolResultBlock> results = indexToolResults(context);
        List<ChatMessageView> views = new ArrayList<>();
        for (Msg msg : context) {
            ChatMessageView view = toView(msg, results);
            if (view != null && isRenderable(view)) {
                views.add(view);
            }
        }
        return views;
    }

    /**
     * 这条消息值不值得显示。
     *
     * <p>「只传了文件、一个字没打」的用户消息 {@code text} 是空的，但必须显示出来（否则用户
     * 会以为自己没发出去）；系统提示词这类既没文本又没过程内容的就不占地方。
     */
    private static boolean isRenderable(ChatMessageView view) {
        return notBlank(view.text()) || !view.attachments().isEmpty() || !view.steps().isEmpty();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 从上下文里挑出「真正还在等确认」的工具调用。
     *
     * <p>不能只看 {@code state == ASKING}：框架在用户拒绝后并不会改写 tool_use 的 state，
     * 拒绝结果只落在随后的 tool_result 上。只按 state 判会让已经处理完的会话一直被当成
     * 待确认，后续消息全被 409 拦下、会话卡死 —— 这是历史会话/确认帧两个入口共用的唯一口径。
     */
    public List<ToolUseBlock> awaitingConfirmation(List<Msg> context) {
        Map<String, ToolResultBlock> results = indexToolResults(context);
        List<ToolUseBlock> pending = new ArrayList<>();
        for (Msg msg : context) {
            if (msg == null || msg.getRole() != MsgRole.ASSISTANT) {
                continue;
            }
            for (ToolUseBlock use : msg.getContentBlocks(ToolUseBlock.class)) {
                if (use.getState() == ToolCallState.ASKING && !results.containsKey(use.getId())) {
                    pending.add(use);
                }
            }
        }
        return pending;
    }

    /** 从上下文里挑出仍在等待确认的操作视图（用户刷新页面后还要能把确认框还原出来） */
    public List<PendingActionView> pendingActions(List<Msg> context) {
        return awaitingConfirmation(context).stream().map(this::toPending).toList();
    }

    public PendingActionView toPending(ToolUseBlock use) {
        ToolCatalog.ToolView view = toolCatalog.viewOf(use.getName());
        return new PendingActionView(
                use.getId(),
                use.getName(),
                view.title(),
                view.confirmReason() != null
                        ? view.confirmReason()
                        : "该工具未标记为只读，按最小权限原则也需要你确认",
                view.risky(),
                use.getInput() == null ? Map.of() : use.getInput());
    }

    private ChatMessageView.ToolCallView toToolCallView(
            ToolUseBlock use, ToolResultBlock result, boolean asking) {
        ToolCatalog.ToolView view = toolCatalog.viewOf(use.getName());
        String text = result == null ? null : extractResultText(result);
        boolean denied = result != null && result.getState() == ToolResultState.DENIED;
        return new ChatMessageView.ToolCallView(
                use.getId(),
                use.getName(),
                view.title(),
                view.confirmReason(),
                view.risky(),
                displayState(use, result, asking, denied),
                use.getInput() == null ? Map.of() : use.getInput(),
                text,
                denied);
    }

    /**
     * 工具调用的展示状态。
     *
     * <p>框架在用户拒绝后不会把 {@code tool_use.state} 从 asking 改掉（拒绝只记在结果上），
     * 直接把 state 透出去，历史里一条早就被拒绝的记录会一直显示「等待确认」。
     * 口径：有结果以结果为准，没结果才用调用本身的状态。
     */
    private static String displayState(
            ToolUseBlock use, ToolResultBlock result, boolean asking, boolean denied) {
        if (denied) {
            return "denied";
        }
        if (result != null) {
            ToolResultState state = result.getState();
            if (state == ToolResultState.ERROR) {
                return "error";
            }
            if (state == ToolResultState.INTERRUPTED) {
                return "interrupted";
            }
            if (state == ToolResultState.RUNNING) {
                return "submitted";
            }
            return "success";
        }
        if (asking) {
            return "asking";
        }
        return use.getState() == null ? null : use.getState().getValue();
    }

    private Map<String, ToolResultBlock> indexToolResults(List<Msg> context) {
        Map<String, ToolResultBlock> index = new HashMap<>();
        for (Msg msg : context) {
            if (msg == null) {
                continue;
            }
            for (ContentBlock block : msg.getContent()) {
                if (block instanceof ToolResultBlock result && result.getId() != null) {
                    index.put(result.getId(), result);
                }
            }
        }
        return index;
    }

    private String extractResultText(ToolResultBlock result) {
        StringBuilder sb = new StringBuilder();
        for (ContentBlock block : result.getOutput()) {
            if (block instanceof TextBlock text) {
                sb.append(text.getText());
            }
        }
        String out = sb.toString();
        return out.length() > MAX_RESULT_CHARS ? out.substring(0, MAX_RESULT_CHARS) + "…（已截断）" : out;
    }
}
