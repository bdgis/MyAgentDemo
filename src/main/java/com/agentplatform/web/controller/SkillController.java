package com.agentplatform.web.controller;

import com.agentplatform.common.Result;
import com.agentplatform.common.BizErrorCode;
import com.agentplatform.common.BizException;
import com.agentplatform.runtime.skill.SkillService;
import com.agentplatform.runtime.skill.SkillVisibility;
import com.agentplatform.web.CurrentUser;
import com.agentplatform.web.dto.SkillDetailView;
import com.agentplatform.web.dto.SkillOptionsView;
import com.agentplatform.web.dto.SkillOptionsView.VisibilityOption;
import com.agentplatform.web.dto.SkillSummaryView;
import com.agentplatform.web.dto.SkillUpsertRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 技能管理接口 —— 需求里的「个人可上传 skill，可见及使用范围可开放给某小组」。
 *
 * <p>三条口径写在这里，方便前端只按接口文档办事：
 * <ol>
 *   <li>列表/详情只返回当前用户<b>可见</b>的技能，别人的私有技能查不到（表现为 404，不是 403，
 *       避免用来探测名字是否存在）；</li>
 *   <li>修改/删除只有上传者本人可以，其他人一律 403（{@code SKILL_NOT_EDITABLE}）；</li>
 *   <li><b>可见即可用</b>：这里能看到的技能，就是对话时模型能加载的技能，
 *       由同一个 {@link SkillVisibility}+策略类判定，可用 {@code /api/debug/skill-consistency} 自检。</li>
 * </ol>
 *
 * <p>技能名不允许改（它是框架里的主键，也是 prompt 里模型引用的标识），改名请「新建 + 删除旧的」。
 */
@RestController
@RequestMapping("/api/skills")
public class SkillController {

    private final SkillService skillService;

    public SkillController(SkillService skillService) {
        this.skillService = skillService;
    }

    /** GET /api/skills?keyword=xxx —— 当前用户可见可用的技能列表 */
    @GetMapping
    public Result<List<SkillSummaryView>> list(CurrentUser user,
                                              @RequestParam(required = false) String keyword) {
        return Result.ok(skillService.list(user.userId(), keyword));
    }

    /** GET /api/skills/options —— 表单要用的可见性文案与命名规则 */
    @GetMapping("/options")
    public Result<SkillOptionsView> options() {
        List<VisibilityOption> visibilities =
                List.of(
                        new VisibilityOption(
                                SkillVisibility.PRIVATE.name(),
                                SkillVisibility.PRIVATE.displayName(),
                                "只有你自己能看到并使用"),
                        new VisibilityOption(
                                SkillVisibility.GROUP.name(),
                                SkillVisibility.GROUP.displayName(),
                                "被勾选小组的成员和你自己可见可用"),
                        new VisibilityOption(
                                SkillVisibility.ALL.name(),
                                SkillVisibility.ALL.displayName(),
                                "平台所有用户可见可用"));
        return Result.ok(
                new SkillOptionsView(
                        visibilities,
                        "^[\\u4e00-\\u9fa5A-Za-z0-9_-]{1,64}$",
                        "技能名称只能用中文、字母、数字、下划线、连字符，长度 1-64",
                        List.of(".md", ".zip"),
                        SkillVisibility.PRIVATE.name()));
    }

    /** GET /api/skills/{name} —— 技能详情（正文 + 资源文件） */
    @GetMapping("/{name}")
    public Result<SkillDetailView> detail(CurrentUser user, @PathVariable String name) {
        return Result.ok(skillService.detail(user.userId(), name));
    }

    /**
     * POST /api/skills —— 新建技能。
     *
     * <p>请求体示例：
     * <pre>
     * {"name":"结算核对","description":"核对商户结算单差异","content":"# 步骤\n1. …",
     *  "resources":{"scripts/check.sql":"SELECT 1"},"visibility":"GROUP","groupIds":["g_ops"]}
     * </pre>
     *
     * <p>重名返回 409 {@code SKILL_NAME_CONFLICT}，服务端不会自动改名。
     */
    @PostMapping
    public Result<SkillDetailView> create(CurrentUser user, @Valid @RequestBody SkillUpsertRequest request) {
        return Result.ok(skillService.create(user.userId(), request));
    }

    /**
     * POST /api/skills/upload —— 用文件建技能（multipart/form-data，字段 file + visibility + groupIds）。
     *
     * <p>zip 里可以带脚本/参考文件，解析交给框架的 SkillUtil；
     * 权限元数据由服务端按本次请求覆盖写入，SKILL.md 里自己写的 ownerUserId 一律无效。
     */
    @PostMapping("/upload")
    public Result<SkillDetailView> upload(
            CurrentUser user,
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String visibility,
            @RequestParam(required = false) List<String> groupIds) {
        if (file == null || file.isEmpty()) {
            throw new BizException(BizErrorCode.INVALID_REQUEST, "上传文件为空");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BizException(BizErrorCode.INVALID_REQUEST, "读取上传文件失败：" + e.getMessage());
        }
        return Result.ok(
                skillService.upload(user.userId(), file.getOriginalFilename(), bytes, visibility, groupIds));
    }

    /** PUT /api/skills/{name} —— 修改技能（描述 / 正文 / 资源 / 可见范围；技能名不可改） */
    @PutMapping("/{name}")
    public Result<SkillDetailView> update(
            CurrentUser user, @PathVariable String name, @Valid @RequestBody SkillUpsertRequest request) {
        return Result.ok(skillService.update(user.userId(), name, request));
    }

    /** DELETE /api/skills/{name} —— 删除技能，只有上传者能删 */
    @DeleteMapping("/{name}")
    public Result<Void> delete(CurrentUser user, @PathVariable String name) {
        skillService.delete(user.userId(), name);
        return Result.ok();
    }
}
