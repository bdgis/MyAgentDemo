package com.agentplatform.web.dto;

/**
 * 小组选项（技能授权时勾选）。
 *
 * @param groupId     小组ID，提交给 {@code /api/skills} 的 groupIds
 * @param name        小组名
 * @param memberCount 成员数，帮助上传者判断「开放出去大概多少人能用」
 */
public record GroupOptionView(String groupId, String name, int memberCount) {
}
