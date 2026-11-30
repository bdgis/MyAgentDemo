package com.agentplatform.web.dto;

import java.util.List;

/**
 * 历史会话列表项。
 *
 * <p>数据来源全部是框架的 {@code AgentStateStore}：{@code listSessionIds} 拿ID集合，
 * {@code AgentState.context} 派生标题和时间。本项目没有会话表，也就没有「会话元数据」和
 * 「对话内容」两套数据对不上的问题。
 *
 * @param sessionId       会话ID
 * @param title           首条用户消息前 30 字，作为标题
 * @param lastActiveAt    最后一条消息时间（ISO-8601）
 * @param messageCount    能看到的气泡消息条数，与会话详情接口同口径（工具调用并入助手消息）
 * @param pendingActions  未处理的风险确认，非空时列表项要显示红点
 */
public record SessionSummaryView(
        String sessionId,
        String title,
        String lastActiveAt,
        int messageCount,
        List<PendingActionView> pendingActions) {
}
