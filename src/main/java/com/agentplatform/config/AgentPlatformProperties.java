package com.agentplatform.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 平台可调参数，全部走配置文件，生产用环境变量覆盖（见 application.yml）。
 */
@ConfigurationProperties(prefix = "agent-platform")
public class AgentPlatformProperties {

    private Dashscope dashscope = new Dashscope();
    private Agent agent = new Agent();
    private Attachment attachment = new Attachment();
    private Skill skill = new Skill();

    /** SSE 长连接超时（毫秒）；与 spring.mvc.async.request-timeout 保持一致 */
    private long sseTimeoutMs = 600_000L;

    public Dashscope getDashscope() {
        return dashscope;
    }

    public void setDashscope(Dashscope dashscope) {
        this.dashscope = dashscope;
    }

    public Agent getAgent() {
        return agent;
    }

    public void setAgent(Agent agent) {
        this.agent = agent;
    }

    public Attachment getAttachment() {
        return attachment;
    }

    public void setAttachment(Attachment attachment) {
        this.attachment = attachment;
    }

    public Skill getSkill() {
        return skill;
    }

    public void setSkill(Skill skill) {
        this.skill = skill;
    }

    public long getSseTimeoutMs() {
        return sseTimeoutMs;
    }

    public void setSseTimeoutMs(long sseTimeoutMs) {
        this.sseTimeoutMs = sseTimeoutMs;
    }

    /** 模型接入配置 */
    public static class Dashscope {
        private String apiKey;
        /** 纯文本 / 文档问答用的模型 */
        private String textModel = "qwen-plus";
        /** 带图片附件时切换到的多模态模型 */
        private String visionModel = "qwen3-vl-plus";
        /**
         * 是否允许走视觉模型。关掉后图片不会被送进模型，附件解析会给出「暂不支持图片」的提示，
         * 用于该 key 没有多模态权限时的明确降级。
         */
        private boolean visionEnabled = true;
        /**
         * 是否开启思考模式（DashScope {@code enable_thinking}），文本模型和视觉模型共用这一个开关。
         *
         * <p>开启后模型会先流式返回 {@code reasoning_content}，框架把它包成
         * {@code ThinkingBlock}，对外发出 {@code THINKING_BLOCK_START/DELTA/END} 事件，
         * 前端就能把「它是怎么想的」显示出来；同时 ThinkingBlock 会随会话上下文一起持久化，
         * 所以历史会话回看也能看到当时的思考内容。
         *
         * <p>视觉模型也要开：带图片的那一轮整轮都路由到 {@link #visionModel}，如果只给文本模型开，
         * 就会出现「传了图就没有执行过程」，面板时好时坏。实测 qwen3-vl-plus 支持该参数。
         *
         * <p>关掉它前端不会报错——执行过程面板只是少掉「思考」节点，工具步骤照旧显示。
         * 代价是开启后每轮多一次思考输出（延迟和 tokens 都会涨），见 {@code usage} 帧里的
         * {@code reasoningTokens}。
         */
        private boolean enableThinking = true;

        public boolean isEnableThinking() {
            return enableThinking;
        }

        public void setEnableThinking(boolean enableThinking) {
            this.enableThinking = enableThinking;
        }

        public boolean isVisionEnabled() {
            return visionEnabled;
        }

        public void setVisionEnabled(boolean visionEnabled) {
            this.visionEnabled = visionEnabled;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getTextModel() {
            return textModel;
        }

        public void setTextModel(String textModel) {
            this.textModel = textModel;
        }

        public String getVisionModel() {
            return visionModel;
        }

        public void setVisionModel(String visionModel) {
            this.visionModel = visionModel;
        }
    }

    /** Agent 本体配置 */
    public static class Agent {
        private String name = "搭办助手";
        /** ReAct 循环上限，防止模型反复调工具停不下来 */
        private int maxIters = 10;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public int getMaxIters() {
            return maxIters;
        }

        public void setMaxIters(int maxIters) {
            this.maxIters = maxIters;
        }
    }

    /** 附件处理配置 */
    public static class Attachment {
        /** 抽取出的文本注入上下文前的截断上限（字符数，按单个文件算） */
        private int maxTextChars = 20_000;
        /**
         * 单条消息最多携带几个附件。
         *
         * <p>一次多选是产品要求，但每个附件都要占上下文，数量必须有个天花板，
         * 否则一条消息塞 50 个文件会把会话直接压垮。
         */
        private int maxPerMessage = 10;
        /**
         * 单条消息里所有文档抽取文本的合计字符上限。
         *
         * <p>{@code maxTextChars} 只管单个文件，多个文件叠加后总量还是要爆；
         * 超了这个上限直接明确报错让用户减少文件或拆分问题，
         * 不做静默截断——悄悄少喂内容会让模型给出错误结论，比报错更糟。
         */
        private int maxTotalCharsPerMessage = 60_000;

        public int getMaxTotalCharsPerMessage() {
            return maxTotalCharsPerMessage;
        }

        public void setMaxTotalCharsPerMessage(int maxTotalCharsPerMessage) {
            this.maxTotalCharsPerMessage = maxTotalCharsPerMessage;
        }

        public int getMaxPerMessage() {
            return maxPerMessage;
        }

        public void setMaxPerMessage(int maxPerMessage) {
            this.maxPerMessage = maxPerMessage;
        }

        public int getMaxTextChars() {
            return maxTextChars;
        }

        public void setMaxTextChars(int maxTextChars) {
            this.maxTextChars = maxTextChars;
        }
    }

    /**
     * 技能存储配置。表结构由框架自己建、自己读写，这里只是告诉框架建在哪个库、叫什么名，
     * 目的是让技能落在业务库 {@code agent_ai} 而不是框架默认的 {@code agentscope} 库。
     */
    public static class Skill {
        private String databaseName = "agent_ai";
        private String skillsTableName = "agentscope_skills";
        private String resourcesTableName = "agentscope_skill_resources";

        public String getDatabaseName() {
            return databaseName;
        }

        public void setDatabaseName(String databaseName) {
            this.databaseName = databaseName;
        }

        public String getSkillsTableName() {
            return skillsTableName;
        }

        public void setSkillsTableName(String skillsTableName) {
            this.skillsTableName = skillsTableName;
        }

        public String getResourcesTableName() {
            return resourcesTableName;
        }

        public void setResourcesTableName(String resourcesTableName) {
            this.resourcesTableName = resourcesTableName;
        }
    }
}
