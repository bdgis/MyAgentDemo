package com.agentplatform.web.dto;

import java.util.Map;

/**
 * 技能详情（编辑弹窗用）。
 *
 * @param summary   列表字段
 * @param content   SKILL.md 正文（不含 front-matter），即注入模型的主体内容
 * @param resources 资源文件：相对路径 -> 文本内容
 */
public record SkillDetailView(SkillSummaryView summary, String content, Map<String, String> resources) {

    public static SkillDetailView of(
            SkillSummaryView summary, String content, Map<String, String> resources) {
        return new SkillDetailView(summary, content, resources == null ? Map.of() : resources);
    }
}
