package com.agentplatform.runtime.skill;

/**
 * 我们写在框架 {@code AgentSkill.metadata}（落库为 {@code metadata_json}）里的自定义键。
 *
 * <p>注意 {@code name} / {@code description} 是框架保留键，由 {@link io.agentscope.core.skill.AgentSkill}
 * 自己维护，这里不重复定义。
 */
public final class SkillMetadataKeys {

    /** 取值见 {@link SkillVisibility#name()} */
    public static final String VISIBILITY = "visibility";

    /** 上传者 userId，决定谁能改/删 */
    public static final String OWNER_USER_ID = "ownerUserId";

    /** 上传者展示名，列表页直接显示，避免为了一个名字再查一次用户表 */
    public static final String OWNER_NAME = "ownerName";

    /** {@link SkillVisibility#GROUP} 时授权的小组ID列表，元素为 String */
    public static final String GROUP_IDS = "groupIds";

    /** 创建时间（ISO-8601 字符串，Jackson 往返为 String 最稳） */
    public static final String CREATED_AT = "createdAt";

    /** 最后修改时间（ISO-8601 字符串） */
    public static final String UPDATED_AT = "updatedAt";

    private SkillMetadataKeys() {
    }
}
