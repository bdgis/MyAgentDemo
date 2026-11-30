package com.agentplatform.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/**
 * 新建 / 修改技能的请求体。
 *
 * @param name        技能名；只允许中文、字母、数字、下划线和连字符（同时是 AgentScope 的技能标识）
 * @param description 一句话描述，会渲染进 system prompt，影响模型是否选择调用该技能
 * @param content     技能正文（Markdown）
 * @param resources   可选资源文件：相对路径 -> 文本内容，如 {@code scripts/run.py}
 * @param visibility  PRIVATE / GROUP / ALL，缺省 PRIVATE
 * @param groupIds    visibility=GROUP 时必填，授权可见的小组
 */
public record SkillUpsertRequest(
        @NotBlank(message = "技能名称不能为空")
                @Size(max = 64, message = "技能名称不能超过 64 个字符")
                @Pattern(
                        regexp = "^[\\u4e00-\\u9fa5A-Za-z0-9_-]+$",
                        message = "技能名称只能包含中文、字母、数字、下划线和连字符")
                String name,

        @NotBlank(message = "技能描述不能为空")
                @Size(max = 500, message = "技能描述不能超过 500 个字符")
                String description,

        @NotBlank(message = "技能内容不能为空")
                String content,

                Map<String, String> resources,

                @Pattern(regexp = "^(PRIVATE|GROUP|ALL)$", message = "visibility 只能是 PRIVATE / GROUP / ALL")
                String visibility,

                List<String> groupIds) {

    /** 归一化后的可见性，缺省 PRIVATE */
    public String normalizedVisibility() {
        return visibility == null || visibility.isBlank() ? "PRIVATE" : visibility.trim().toUpperCase();
    }

    /** 归一化后的小组列表：去空、去重、保序 */
    public List<String> normalizedGroupIds() {
        if (groupIds == null) {
            return List.of();
        }
        return groupIds.stream().filter(g -> g != null && !g.isBlank()).map(String::trim).distinct().toList();
    }
}
