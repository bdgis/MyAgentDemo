package com.agentplatform.web.dto;

import java.util.List;

/**
 * 会话详情（点开历史会话时一次性返回）。
 *
 * @param sessionId   会话ID
 * @param title       派生标题
 * @param lastActiveAt 最后一条消息时间
 * @param messages    对话内容（含工具调用与结果）
 * @param attachments 该会话上传过的文件
 * @param pendingActions 还没处理的风险确认；非空时前端要禁用输入框并弹确认
 * @param visibleSkills 当前用户此刻可见的技能名，用于和历史快照对照
 */
public record SessionDetailView(
        String sessionId,
        String title,
        String lastActiveAt,
        List<ChatMessageView> messages,
        List<AttachmentView> attachments,
        List<PendingActionView> pendingActions,
        List<String> visibleSkills) {
}
