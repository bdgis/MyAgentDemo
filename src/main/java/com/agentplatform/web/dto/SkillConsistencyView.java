package com.agentplatform.web.dto;

import java.util.List;

/**
 * skill 权限三层一致性自检结果 —— 交付验收时看这个，而不是靠人肉比对。
 *
 * <p>三层分别是：
 * <ol>
 *   <li>{@code pageSkills}：技能管理页 {@code GET /api/skills} 给你的列表；</li>
 *   <li>{@code runtimeSkills}：运行时仓库 {@code getAllSkills(RuntimeContext)} 放行的集合；</li>
 *   <li>{@code promptSkills}：模型这一轮真实收到的 system prompt 里 {@code <available_skills>} 的技能名。</li>
 * </ol>
 * 三者必须完全相同。第 3 层是从拦截下来的成品 prompt 里正则解析的，
 * 所以它代表「模型实际看到的」，不是我们声称的。
 *
 * @param consistent     三层是否一致（含「没抓到 prompt 快照」时为 false，并给出原因）
 * @param userId         自检的用户
 * @param sessionId      会话（prompt 快照按会话存）
 * @param pageSkills     第 1 层
 * @param runtimeSkills  第 2 层
 * @param promptSkills   第 3 层；未对话过时为空
 * @param leakedInPrompt 出现在 prompt 但策略不该放行 —— 必须为空，空即无越权
 * @param missingInPrompt 策略放行了但 prompt 里没有 —— 说明注入链路有问题
 * @param promptChars    本轮 prompt 字符数
 * @param capturedAt     快照时间（ISO-8601），null 表示还没抓到
 * @param note           结论或下一步操作提示
 * @param prompt         完整 prompt 原文，仅在 includePrompt=true 时返回，便于人工核对
 */
public record SkillConsistencyView(
        boolean consistent,
        String userId,
        String sessionId,
        List<String> pageSkills,
        List<String> runtimeSkills,
        List<String> promptSkills,
        List<String> leakedInPrompt,
        List<String> missingInPrompt,
        Integer promptChars,
        String capturedAt,
        String note,
        String prompt) {
}
