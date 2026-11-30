package com.agentplatform.runtime.skill;

import com.agentplatform.persistence.mapper.GroupMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 把 userId 解析成 {@link SkillAudience}，带 30 秒成员关系缓存。
 *
 * <p>为什么要有缓存：{@link GroupScopedSkillRepository#getAllSkills(io.agentscope.core.agent.RuntimeContext)}
 * 每次 {@code agent.call()} 都会被 {@code DynamicSkillMiddleware} 调用一次，属于热路径；
 * 小组成员变化频率极低，30 秒的延迟在产品上可接受。
 *
 * <p>改小组人员后想立刻生效：调 {@link #invalidate(String)}（本类在成员变更处显式调用）。
 */
@Component
public class SkillAudienceResolver {

    private static final long CACHE_TTL_MS = 30_000L;

    private final GroupMapper groupMapper;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public SkillAudienceResolver(GroupMapper groupMapper) {
        this.groupMapper = groupMapper;
    }

    /** 解析当前身份；userId 为空时返回「无小组的匿名视角」，只能看到 ALL 技能 */
    public SkillAudience resolve(String userId) {
        if (userId == null || userId.isBlank()) {
            return new SkillAudience(userId, Set.of());
        }
        long now = System.currentTimeMillis();
        Cached cached = cache.get(userId);
        if (cached != null && cached.expiresAt > now) {
            return new SkillAudience(userId, cached.groupIds);
        }
        List<String> groups = groupMapper.listGroupIdsByUser(userId);
        Set<String> groupIds = groups == null ? Set.of() : Set.copyOf(groups);
        cache.put(userId, new Cached(groupIds, now + CACHE_TTL_MS));
        return new SkillAudience(userId, groupIds);
    }

    /** 成员关系变更时调用，让下一次解析重新查库 */
    public void invalidate(String userId) {
        if (userId != null) {
            cache.remove(userId);
        }
    }

    public void invalidateAll() {
        cache.clear();
    }

    private record Cached(Set<String> groupIds, long expiresAt) {
    }
}
