package com.agentplatform.config;

import com.agentplatform.runtime.audit.SystemPromptAuditMiddleware;
import com.agentplatform.runtime.model.MultimodalRoutingModel;
import com.agentplatform.runtime.skill.GroupScopedSkillRepository;
import com.agentplatform.runtime.skill.SkillAudienceResolver;
import com.agentplatform.runtime.skill.SkillVisibilityPolicy;
import com.agentplatform.runtime.tool.OpsTools;
import com.agentplatform.runtime.tool.ToolCatalog;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.model.Model;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;
import io.agentscope.core.skill.repository.mysql.MysqlSkillRepository;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.extensions.jdbc.JdbcDistributedStore;
import io.agentscope.extensions.jdbc.dialect.AbstractJdbcDialect;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.dashscope.formatter.DashScopeChatFormatter;
import java.util.List;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * AgentScope 运行时装配。
 *
 * <p>三条硬性原则：
 * <ol>
 *   <li><b>会话状态和技能存储全部用框架原生实现</b>：{@link JdbcDistributedStore} 建
 *       {@code agentscope_sessions}，{@link MysqlSkillRepository} 建
 *       {@code agentscope_skills} + {@code agentscope_skill_resources}。
 *       本项目不自建会话表、不给框架表加列、不为框架表写 Mapper。
 *       全库共 8 张表，没有重复也没有多余：框架 3 张（上述）+ 业务 5 张（{@code ai_user}、
 *       {@code ai_group}、{@code ai_group_member}、{@code ai_attachment}、
 *       {@code ai_operation_audit}，最后一张是框架没有「审计」概念才自建的留痕表）。
 *       框架方言层默认还会顺带建的
 *       {@code agentscope_store}（沙箱工作区 KV）/ {@code agentscope_snapshots}（沙箱快照）
 *       本项目用不到，已显式关闭，见 {@link #agentStateStore}。</li>
 *   <li><b>Agent 是单例</b>：{@link ReActAgent} 本身无状态，会话隔离由每次调用传入的
 *       {@code RuntimeContext(userId, sessionId)} 决定。不要按请求 new Agent
 *       （官方部分示例那么写是因为它们把 sessionId 塞进了 builder）。</li>
 *   <li><b>权限白名单</b>：{@link PermissionMode#DEFAULT} 下没匹配到 ALLOW 规则的工具默认走 ASK，
 *       所以每个免确认工具都要显式登记，风险工具不登记即天然进入确认流程。</li>
 * </ol>
 */
@Configuration(proxyBeanMethods = false)
public class AgentScopeConfig {

    private static final Logger log = LoggerFactory.getLogger(AgentScopeConfig.class);

    /**
     * 会话状态存储。表由框架自己建（{@code createIfNotExist=true}），
     * 带 version 列做 CAS 乐观锁，所以同一 (userId, sessionId) 的并发写会被框架串行化保护。
     *
     * <p><b>为什么不用 {@code JdbcDistributedStore.create(dataSource)} 单参重载</b>：
     * 那个重载内部走 {@code AbstractJdbcDialect.from(ds).build()}，方言 builder 的
     * {@code autoCreateTable} 默认是 {@code true}，会在 build 时一次性执行
     * {@code createTableDdls()} = store + sessions + snapshots <b>三套</b>建表语句，
     * 于是凭空多出 {@code agentscope_store}（沙箱工作区 KV）和 {@code agentscope_snapshots}
     * （沙箱快照）两张永远为空的表。本项目只调 {@code agentStateStore()}，
     * 而 {@link io.agentscope.extensions.jdbc.state.JdbcAgentStateStore} 自己的
     * {@code createIfNotExist=true} 只执行 {@code sessionStateCreateTableDdls()}，
     * 即只建 {@code agentscope_sessions}。所以这里显式关掉方言层的自动建表，
     * 把建表责任收敛回真正用得到它的那个组件。
     */
    @Bean
    public AgentStateStore agentStateStore(DataSource dataSource) {
        AbstractJdbcDialect dialect = AbstractJdbcDialect.from(dataSource).autoCreateTable(false).build();
        AgentStateStore store = JdbcDistributedStore.create(dataSource, dialect).agentStateStore();
        log.info("AgentStateStore ready: {} (仅建 agentscope_sessions，方言层自动建表已关闭)",
                store.getClass().getSimpleName());
        return store;
    }

    /**
     * 框架原生技能仓库。注意 {@code databaseName} 指向业务库 agent_ai，
     * 技能表和自建表落在同一个库里，备份和权限都好管。
     */
    @Bean
    public MysqlSkillRepository mysqlSkillRepository(
            DataSource dataSource, AgentPlatformProperties properties) {
        AgentPlatformProperties.Skill skill = properties.getSkill();
        return MysqlSkillRepository.builder(dataSource)
                .databaseName(skill.getDatabaseName())
                .skillsTableName(skill.getSkillsTableName())
                .resourcesTableName(skill.getResourcesTableName())
                .createIfNotExist(true)
                .writeable(true)
                .build();
    }

    /**
     * 权限过滤后的技能仓库 —— Agent 实际拿到的就是它。
     *
     * <p>框架的 {@code DynamicSkillMiddleware} 在每次 call 时调用它的
     * {@code getAllSkills(RuntimeContext)}，所以过滤发生在技能块渲染进 prompt <b>之前</b>。
     */
    @Bean
    public GroupScopedSkillRepository groupScopedSkillRepository(
            MysqlSkillRepository mysqlSkillRepository,
            SkillAudienceResolver audienceResolver,
            SkillVisibilityPolicy policy) {
        return new GroupScopedSkillRepository(mysqlSkillRepository, audienceResolver, policy);
    }

    @Bean
    public SystemPromptAuditMiddleware systemPromptAuditMiddleware() {
        return new SystemPromptAuditMiddleware();
    }

    /**
     * 文本模型 + 视觉模型 + 自动路由。
     *
     * <p>{@code stream} 必须为 true，否则 SSE 只能整段返回。
     *
     * <p>思考模式对两个模型一起开：带图片时整轮都会路由到视觉模型，如果那边不开思考，
     * 「传了图就没有执行过程」，界面会时好时坏。实测该 key 的 qwen3-vl-plus 会正常返回
     * {@code reasoning_content}；换成不支持思考的视觉模型时，把 {@code enable-thinking}
     * 关掉即可（一个开关管两条路，不用分别试）。
     */
    @Bean
    public Model agentModel(AgentPlatformProperties properties) {
        AgentPlatformProperties.Dashscope ds = properties.getDashscope();
        boolean thinking = ds.isEnableThinking();
        Model text = dashscope(ds.getApiKey(), ds.getTextModel(), thinking);
        Model vision = ds.isVisionEnabled() ? dashscope(ds.getApiKey(), ds.getVisionModel(), thinking) : null;
        log.info(
                "Model route: text={}, vision={}, enableThinking={}",
                ds.getTextModel(),
                vision == null ? "disabled" : ds.getVisionModel(),
                thinking);
        return new MultimodalRoutingModel(text, vision, ds.isVisionEnabled());
    }

    private Model dashscope(String apiKey, String modelName, boolean enableThinking) {
        return DashScopeChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .stream(true)
                .enableThinking(enableThinking)
                .formatter(new DashScopeChatFormatter())
                .build();
    }

    @Bean
    public Toolkit agentToolkit(OpsTools opsTools) {
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(opsTools);
        log.info("Toolkit tools after registration: {}", toolkit.getToolNames());
        return toolkit;
    }

    /**
     * 权限上下文：白名单放行只读工具，风险工具交给 ASK 流程。
     *
     * <p>规则会被框架持久化进 {@code AgentState.permission_context}，
     * 所以用户点「以后都允许」之后，同一会话内后续调用不再打扰。
     */
    @Bean
    public PermissionContextState permissionContextState(ToolCatalog toolCatalog) {
        PermissionContextState.Builder builder = PermissionContextState.builder().mode(PermissionMode.DEFAULT);
        for (String tool : toolCatalog.autoAllowToolNames()) {
            // ruleContent=null 表示该工具全量放行（不区分入参）
            builder.addAllowRule(tool, new PermissionRule(tool, null, PermissionBehavior.ALLOW, "platform-policy"));
        }
        for (String gated : toolCatalog.confirmToolNames()) {
            builder.addAskRule(gated, new PermissionRule(gated, null, PermissionBehavior.ASK, "platform-policy"));
        }
        log.info(
                "Permission rules: mode=DEFAULT(白名单), allow={}, ask={}",
                toolCatalog.autoAllowToolNames(),
                toolCatalog.confirmToolNames());
        return builder.build();
    }

    /**
     * 全站唯一的 Agent 实例。
     *
     * <p>{@code maxIters} 限制 ReAct 循环轮数，防止模型反复调工具停不下来把 token 烧光。
     */
    @Bean
    public ReActAgent reActAgent(
            AgentPlatformProperties properties,
            Model agentModel,
            Toolkit agentToolkit,
            AgentStateStore agentStateStore,
            GroupScopedSkillRepository skillRepository,
            PermissionContextState permissionContextState,
            SystemPromptAuditMiddleware auditMiddleware) {
        ReActAgent agent =
                ReActAgent.builder()
                        .name(properties.getAgent().getName())
                        .sysPrompt(systemPrompt(properties))
                        .model(agentModel)
                        .toolkit(agentToolkit)
                        .stateStore(agentStateStore)
                        .skillRepository(skillRepository)
                        .permissionContext(permissionContextState)
                        .maxIters(properties.getAgent().getMaxIters())
                        // 审计中间件必须显式挂上；skillRepository 已经自动挂了 DynamicSkillMiddleware
                        .middleware(auditMiddleware)
                        .build();
        log.info(
                "ReActAgent ready: name={}, tools={}, model={}",
                agent.getName(),
                agentToolkit.getToolNames(),
                agentModel.getModelName());
        return agent;
    }

    /**
     * 系统提示词。刻意不写技能清单——那是 {@code DynamicSkillMiddleware} 每轮按权限动态注入的，
     * 写死在这里会造成「prompt 说有但用户没权限」。
     */
    private String systemPrompt(AgentPlatformProperties properties) {
        return """
                你是「%s」，一个面向内部运营同学的智能助手平台。

                ## 工作方式
                - 能用工具解决的问题就用工具，不要凭空编造数据。
                - 工具返回的内容若标注 [模拟数据]，回答时也要如实说明这是演示数据。
                - 需要执行风险操作时<b>直接调用对应工具</b>：平台会在真正执行前自动弹出确认框让用户批准，
                  被拒绝时不要重试，直接说明已取消。
                  严禁在回答里自己写「请确认」「[确认]」「[取消]」或再造一个询问环节——那只是文字，
                  不会触发平台的确认流程，会让用户以为已经执行了。
                - 用户上传的文件会以「附件」形式出现在消息里：文档类已抽取为文本，图片以原图提供。

                ## 技能
                系统会在下方动态列出<b>当前用户有权限使用</b>的技能。只有出现在列表里的技能才可以加载，
                用 load_skill_through_path 读取后再执行其中描述的步骤。不要向用户描述列表之外的技能。

                ## 回答风格
                - 一律用简体中文回答，结论先行，再给依据。
                - 金额、单号、时间这类关键信息要准确引用工具结果。
                """
                .formatted(properties.getAgent().getName());
    }
}
