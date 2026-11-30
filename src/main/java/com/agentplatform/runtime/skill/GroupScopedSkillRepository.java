package com.agentplatform.runtime.skill;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.AgentSkillRepositoryInfo;
import io.agentscope.core.skill.repository.RuntimeContextSkillRepository;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 按「当前请求身份」过滤技能可见性的仓库装饰器 —— 这是 skill 权限在 <b>Agent 运行时</b> 的落地点。
 *
 * <p>框架原生支持这个扩展点，不需要自己写中间件：
 * {@code ReActAgent.Builder#skillRepository(...)} 会自动装配 {@code DynamicSkillMiddleware}，
 * 而该中间件在每次 {@code call()} 的 {@code onSystemPrompt} 阶段发现仓库实现了
 * {@link RuntimeContextSkillRepository} 时，调用的是 {@link #getAllSkills(RuntimeContext)}
 * （见 agentscope-core {@code DynamicSkillMiddleware#reloadSkills} 第 174-176 行）。
 * 因此过滤发生在「渲染 system prompt 之前」，模型根本看不到无权限的技能，
 * 而不只是「看得到但调不动」。
 *
 * <p>判定逻辑与页面列表完全共用 {@link SkillVisibilityPolicy}，保证所见即所得。
 *
 * <p>关于无 {@link RuntimeContext} 的那几个接口方法（{@link #getAllSkills()} 等）：
 * 一律返回空集合（fail-closed）。因为「没有身份」就等于「不能给你任何人的私有技能」。
 * 框架的运行时路径不会走到这里，只有外部管理代码会，那些代码应当显式用自己的 userId。
 */
public class GroupScopedSkillRepository implements RuntimeContextSkillRepository {

    private static final Logger log = LoggerFactory.getLogger(GroupScopedSkillRepository.class);

    private final AgentSkillRepository delegate;
    private final SkillAudienceResolver audienceResolver;
    private final SkillVisibilityPolicy policy;

    public GroupScopedSkillRepository(
            AgentSkillRepository delegate,
            SkillAudienceResolver audienceResolver,
            SkillVisibilityPolicy policy) {
        this.delegate = delegate;
        this.audienceResolver = audienceResolver;
        this.policy = policy;
    }

    /** 供诊断接口复用：拿到某个身份真正可见的技能集合 */
    public List<AgentSkill> visibleSkills(SkillAudience audience) {
        List<AgentSkill> all = delegate.getAllSkills();
        List<AgentSkill> visible = new ArrayList<>();
        if (all == null) {
            return visible;
        }
        for (AgentSkill skill : all) {
            if (policy.isVisible(skill, audience)) {
                visible.add(skill);
            }
        }
        return visible;
    }

    // ------------------------------------------------------------------
    //  RuntimeContextSkillRepository —— 框架运行时走这里
    // ------------------------------------------------------------------

    @Override
    public List<AgentSkill> getAllSkills(RuntimeContext context) {
        String userId = context != null ? context.getUserId() : null;
        if (userId == null || userId.isBlank()) {
            log.debug("Skill repository called without userId; exposing only ALL-visible skills");
        }
        SkillAudience audience = audienceResolver.resolve(userId);
        return visibleSkills(audience);
    }

    @Override
    public AgentSkill getSkill(String name, RuntimeContext context) {
        if (name == null || name.isBlank()) {
            return null;
        }
        for (AgentSkill skill : getAllSkills(context)) {
            if (name.equals(skill.getName())) {
                return skill;
            }
        }
        // 名字存在但当前身份无权访问：返回 null，让框架表现为「技能不存在」而不是泄漏内容
        return null;
    }

    // ------------------------------------------------------------------
    //  AgentSkillRepository —— 无身份路径，读操作 fail-closed
    // ------------------------------------------------------------------

    @Override
    public AgentSkill getSkill(String name) {
        throw unsupported("getSkill(name)");
    }

    @Override
    public List<String> getAllSkillNames() {
        throw unsupported("getAllSkillNames()");
    }

    @Override
    public List<AgentSkill> getAllSkills() {
        throw unsupported("getAllSkills()");
    }

    /** 写操作与身份无关，权限校验在 {@link SkillService} 里基于 userId 先做过一遍，这里直接透传 */
    @Override
    public boolean save(List<AgentSkill> skills, boolean force) {
        return delegate.save(skills, force);
    }

    @Override
    public boolean delete(String skillName) {
        return delegate.delete(skillName);
    }

    @Override
    public boolean skillExists(String skillName) {
        return delegate.skillExists(skillName);
    }

    @Override
    public AgentSkillRepositoryInfo getRepositoryInfo() {
        return delegate.getRepositoryInfo();
    }

    @Override
    public String getSource() {
        return delegate.getSource();
    }

    @Override
    public void setWriteable(boolean writeable) {
        delegate.setWriteable(writeable);
    }

    @Override
    public boolean isWriteable() {
        return delegate.isWriteable();
    }

    @Override
    public void close() {
        // 底层 MysqlSkillRepository 由 Spring 容器统一关闭，这里不重复释放
    }

    private UnsupportedOperationException unsupported(String method) {
        return new UnsupportedOperationException(
                method
                        + " 需要显式身份，请使用带 RuntimeContext 的重载或 SkillService。"
                        + " 无身份的读取被刻意禁止以避免越权查看他人私有技能。");
    }
}
