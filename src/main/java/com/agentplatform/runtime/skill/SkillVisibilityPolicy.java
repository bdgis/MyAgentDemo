package com.agentplatform.runtime.skill;

import io.agentscope.core.skill.AgentSkill;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * skill 权限判定的唯一实现。
 *
 * <p>页面上的「技能列表」和 Agent 运行时 {@link GroupScopedSkillRepository} 的过滤，
 * 都调用这里的同一份代码，避免「列表页过滤了一套规则、prompt 用了另一套规则」这种最常见的权限漏洞。
 *
 * <p>规则（产品口径：可见即可用，不做二次授权）：
 * <ul>
 *   <li>PRIVATE → 只有上传者本人可见；</li>
 *   <li>GROUP   → 上传者本人 + 授权小组的在组成员可见；</li>
 *   <li>ALL     → 所有人可见；</li>
 *   <li>改/删   → 只有上传者本人（协作者模式本期不做）。</li>
 * </ul>
 */
@Component
public class SkillVisibilityPolicy {

    /** 该 skill 对当前身份是否可见（可见即可用） */
    public boolean isVisible(AgentSkill skill, SkillAudience audience) {
        if (skill == null || audience == null || audience.userId() == null) {
            return false;
        }
        // 数据异常时 fromRaw 已回落到 PRIVATE，这里不会再放开
        SkillVisibility visibility = SkillVisibility.fromRaw(skill.getMetadataValue(SkillMetadataKeys.VISIBILITY));
        if (visibility == SkillVisibility.ALL) {
            return true;
        }
        String owner = ownerOf(skill);
        if (audience.userId().equals(owner)) {
            // 上传者永远能看到自己的，哪怕是 GROUP 且小组已被删
            return true;
        }
        if (visibility == SkillVisibility.PRIVATE) {
            return false;
        }
        return intersects(grantedGroups(skill), audience.groupIds());
    }

    /** 当前身份是否能修改/删除该 skill */
    public boolean isManageable(AgentSkill skill, SkillAudience audience) {
        if (skill == null || audience == null || audience.userId() == null) {
            return false;
        }
        return audience.userId().equals(ownerOf(skill));
    }

    /** 从 metadata 取上传者；缺失时返回 null（此时只有 ALL 才可见，且无人可管理） */
    public String ownerOf(AgentSkill skill) {
        Object owner = skill.getMetadataValue(SkillMetadataKeys.OWNER_USER_ID);
        return owner instanceof String s && !s.isBlank() ? s : null;
    }

    /** 从 metadata 取授权小组；非 List（历史脏数据）按空处理 */
    public List<String> grantedGroups(AgentSkill skill) {
        Object raw = skill.getMetadataValue(SkillMetadataKeys.GROUP_IDS);
        List<String> result = new ArrayList<>();
        if (raw instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
        }
        return result;
    }

    private boolean intersects(List<String> granted, Set<String> mine) {
        if (granted.isEmpty() || mine.isEmpty()) {
            return false;
        }
        for (String g : granted) {
            if (mine.contains(g)) {
                return true;
            }
        }
        return false;
    }
}
