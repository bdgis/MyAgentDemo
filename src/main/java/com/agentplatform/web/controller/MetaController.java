package com.agentplatform.web.controller;

import com.agentplatform.common.Result;
import com.agentplatform.config.AgentPlatformProperties;
import com.agentplatform.runtime.skill.GroupScopedSkillRepository;
import com.agentplatform.runtime.tool.ToolCatalog;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 元信息接口：前端渲染「工具清单」气泡、以及交付时确认「跑的是哪套配置」。
 *
 * <p>这些内容全部来自服务端真实配置，不是前端写死的文案 —— 比如风险工具的中文说明
 * 就是权限引擎用的那份（{@link ToolCatalog}），改一处两边同时生效。
 */
@RestController
@RequestMapping("/api")
public class MetaController {

    private final ToolCatalog toolCatalog;
    private final AgentPlatformProperties properties;
    private final GroupScopedSkillRepository skillRepository;

    public MetaController(
            ToolCatalog toolCatalog,
            AgentPlatformProperties properties,
            GroupScopedSkillRepository skillRepository) {
        this.toolCatalog = toolCatalog;
        this.properties = properties;
        this.skillRepository = skillRepository;
    }

    /** GET /api/tools —— 全部工具及其权限档位（requiresConfirm 直接对应会不会弹确认框） */
    @GetMapping("/tools")
    public Result<List<ToolCatalog.ToolView>> tools() {
        return Result.ok(toolCatalog.all());
    }

    /** GET /api/tools/risky —— 只列需要确认的风险操作（需求文档里的「风险操作用户确认」说明页） */
    @GetMapping("/tools/risky")
    public Result<List<ToolCatalog.ToolView>> riskyTools() {
        return Result.ok(toolCatalog.all().stream().filter(ToolCatalog.ToolView::requiresConfirm).toList());
    }

    /**
     * GET /api/platform —— 当前生效的配置（不含密钥）。
     *
     * <p>刻意把技能表名也回显出来：交付验收时要确认「框架建的表落在 agent_ai 库」，
     * 而不是让人去翻 application.yml。
     */
    @GetMapping("/platform")
    public Result<Map<String, Object>> platform() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("agentName", properties.getAgent().getName());
        data.put("maxIters", properties.getAgent().getMaxIters());
        data.put("textModel", properties.getDashscope().getTextModel());
        data.put("visionModel", properties.getDashscope().getVisionModel());
        data.put("visionEnabled", properties.getDashscope().isVisionEnabled());
        data.put("enableThinking", properties.getDashscope().isEnableThinking());
        data.put("sseTimeoutMs", properties.getSseTimeoutMs());
        data.put("attachmentMaxTextChars", properties.getAttachment().getMaxTextChars());
        data.put("attachmentMaxPerMessage", properties.getAttachment().getMaxPerMessage());
        data.put("attachmentMaxTotalCharsPerMessage", properties.getAttachment().getMaxTotalCharsPerMessage());
        data.put("skillDatabase", properties.getSkill().getDatabaseName());
        data.put("skillTables", List.of(
                properties.getSkill().getSkillsTableName(),
                properties.getSkill().getResourcesTableName()));
        data.put("skillRepository", skillRepository.getRepositoryInfo());
        data.put("autoAllowTools", toolCatalog.autoAllowToolNames());
        data.put("confirmTools", toolCatalog.confirmToolNames());
        return Result.ok(data);
    }
}
