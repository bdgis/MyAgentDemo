package com.agentplatform.web.dto;

import java.util.List;

/**
 * 技能列表项（前端「技能管理」和对话页的技能选择器都用这个）。
 *
 * @param name            技能名，全局唯一，同时是 AgentScope 里的技能标识
 * @param description     一句话说明，会渲染进 system prompt
 * @param visibility      PRIVATE / GROUP / ALL
 * @param visibilityLabel 中文口径，前端直接显示
 * @param ownerUserId     上传者ID
 * @param ownerName       上传者展示名
 * @param groupIds        visibility=GROUP 时的授权小组
 * @param groupNames      授权小组名称，用于展示
 * @param createdAt       ISO-8601
 * @param updatedAt       ISO-8601
 * @param editable        当前用户能否改/删（只有上传者 true）
 * @param resourceCount   附件/脚本资源数量
 */
public record SkillSummaryView(
        String name,
        String description,
        String visibility,
        String visibilityLabel,
        String ownerUserId,
        String ownerName,
        List<String> groupIds,
        List<String> groupNames,
        String createdAt,
        String updatedAt,
        boolean editable,
        int resourceCount) {
}
