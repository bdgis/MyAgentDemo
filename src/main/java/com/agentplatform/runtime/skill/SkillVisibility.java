package com.agentplatform.runtime.skill;

/**
 * skill 可见性（同时决定可用性，产品口径是「可见即可用」）。
 *
 * <p>该枚举以字符串形式存放在框架的 {@code agentscope_skills.metadata_json} 里
 * （键见 {@link SkillMetadataKeys#VISIBILITY}），因此：
 * <ul>
 *   <li>不额外建表、不给框架表加列，权限元数据跟着 skill 本体一起读写；</li>
 *   <li>取值必须只用 {@link #name()}，历史数据里的非法值按最严格的 {@link #PRIVATE} 处理。</li>
 * </ul>
 */
public enum SkillVisibility {

    /** 仅上传者本人可见可用 */
    PRIVATE("仅自己"),

    /** 指定小组成员 + 上传者本人可见可用 */
    GROUP("指定小组"),

    /** 全员可见可用 */
    ALL("所有人");

    private final String displayName;

    SkillVisibility(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    /**
     * 把 metadata_json 里的原始值解析成枚举。
     *
     * <p>解析失败（缺字段、大小写写错、被人手改过库）一律回落到 {@link #PRIVATE}：
     * 权限判定宁可少给权限，也不能多给。
     */
    public static SkillVisibility fromRaw(Object raw) {
        if (raw instanceof String s) {
            for (SkillVisibility v : values()) {
                if (v.name().equalsIgnoreCase(s.trim())) {
                    return v;
                }
            }
        }
        return PRIVATE;
    }
}
