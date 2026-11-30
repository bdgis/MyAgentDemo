package com.agentplatform.web.dto;

import java.util.List;

/**
 * 同步对话接口的返回体（流式接口用它等价的信息，只是拆成了帧）。
 *
 * @param sessionId  生效的会话ID（新建会话时前端由此拿到 id）
 * @param text       助手最终回复
 * @param toolCalls  本轮执行过的工具
 * @param pendingActions 停在等待确认的风险操作，非空表示下一轮必须先确认
 * @param pendingCode 有 pending 时的错误码，方便调用方分支
 * @param errorCode  本轮失败时的错误码，成功为 null
 */
public record ChatSendResponse(
        String sessionId,
        String text,
        List<ToolCallEcho> toolCalls,
        List<PendingActionView> pendingActions,
        String pendingCode,
        String errorCode) {

    /**
     * @param toolCallId 工具调用ID
     * @param toolName   工具名
     * @param title      中文名
     * @param state      success / error / denied 等
     */
    public record ToolCallEcho(String toolCallId, String toolName, String title, String state) {
    }
}
