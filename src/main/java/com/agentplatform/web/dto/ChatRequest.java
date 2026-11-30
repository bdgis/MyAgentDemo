package com.agentplatform.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 发一条消息（流式接口 {@code /api/chat/stream} 与同步接口 {@code /api/chat/send} 共用）。
 *
 * <p>两种用法，用同一个请求体：
 * <ul>
 *   <li><b>普通对话</b>：只填 {@code message}（可带 {@code attachmentIds}）；</li>
 *   <li><b>回应风险确认</b>：填 {@code confirmations}，此时 {@code message} 可为空。
 *       会话上有待确认操作时，不带 confirmations 直接发消息会被拒绝（409），
 *       这是框架权限引擎的硬约束，不是我们自己加的门槛。</li>
 * </ul>
 *
 * @param sessionId     会话ID；留空表示新建会话，服务端会生成并在 done 帧里回传
 * @param message       用户输入文本
 * @param attachmentIds 本条消息要携带的附件ID（已通过 /api/attachments 上传到该会话）
 * @param confirmations 对上一轮风险操作的逐项决定
 */
public record ChatRequest(
        String sessionId,
        @Size(max = 20000, message = "单条消息不能超过 20000 字") String message,
        List<String> attachmentIds,
        List<ConfirmDecision> confirmations) {

    /**
     * 对单个风险操作的裁决。
     *
     * @param toolCallId  待确认工具调用ID，来自 confirm_required 帧，必须原样带回
     * @param approved    true=允许执行，false=拒绝
     * @param alwaysAllow true=本会话内该类操作以后不再询问（写进框架的 permission_context）
     * @param reason      拒绝理由，会作为工具结果告诉模型
     */
    public record ConfirmDecision(
            @NotBlank(message = "toolCallId 不能为空") String toolCallId,
            boolean approved,
            Boolean alwaysAllow,
            String reason) {

        public boolean shouldRemember() {
            return approved && Boolean.TRUE.equals(alwaysAllow);
        }
    }

    public boolean isConfirmationTurn() {
        return confirmations != null && !confirmations.isEmpty();
    }

    public String normalizedMessage() {
        return message == null ? "" : message.trim();
    }
}
