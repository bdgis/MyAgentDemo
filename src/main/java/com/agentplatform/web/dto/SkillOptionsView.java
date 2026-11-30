package com.agentplatform.web.dto;

import java.util.List;

/**
 * 技能表单的元信息（可见性文案、命名规则、支持的上传格式），由服务端给出，避免前后端各写一份。
 *
 * @param visibilities      可见性选项，value 提交给后端，label 给人看
 * @param nameRule          技能名校验规则（正则原文）
 * @param nameRuleMessage   校验失败时给人看的文案
 * @param uploadFormats     上传建技能支持的文件后缀
 * @param defaultVisibility 新建时的默认可见性（最安全的那个）
 */
public record SkillOptionsView(
        List<VisibilityOption> visibilities,
        String nameRule,
        String nameRuleMessage,
        List<String> uploadFormats,
        String defaultVisibility) {

    /**
     * @param value 枚举名：PRIVATE / GROUP / ALL
     * @param label 界面文案：仅自己 / 指定小组 / 所有人
     * @param hint  这档权限的实际含义，写在表单旁边，避免上传者以为「指定小组」只是「列表里能看到」
     */
    public record VisibilityOption(String value, String label, String hint) {
    }
}
