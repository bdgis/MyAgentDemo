package com.agentplatform.runtime.skill;

import java.util.Set;

/**
 * 一次请求的「身份视角」：我是谁 + 我在哪些小组里。
 *
 * <p>页面列表和 Agent 运行时过滤共用同一个 {@link SkillVisibilityPolicy} 判定，
 * 输入都是这个对象，所以「用户在页面上看到的技能集合」和「模型 prompt 里拿到的技能集合」
 * 必然一致（这是本需求里权限部分的核心要求）。
 *
 * @param userId   当前用户ID，非空
 * @param groupIds 当前用户所属小组ID集合，可为空但不能为 null
 */
public record SkillAudience(String userId, Set<String> groupIds) {

    public SkillAudience {
        groupIds = groupIds == null ? Set.of() : Set.copyOf(groupIds);
    }
}
