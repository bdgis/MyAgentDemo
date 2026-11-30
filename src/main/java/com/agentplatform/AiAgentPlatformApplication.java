package com.agentplatform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 企业 AI Agent 平台启动类。
 *
 * <p>技术选型：AgentScope Java 2.0.4（对话内核 / 会话状态 / skill 仓库 / 权限引擎）
 * + Spring Boot 3.5.16（Web + SSE）+ MyBatis 3.0.5（自建表访问）+ MySQL。
 *
 * <p>分工边界（重要）：
 * <ul>
 *   <li>AgentScope 原生负责：会话上下文与历史（agentscope_sessions）、skill 内容与权限元数据
 *       （agentscope_skills / agentscope_skill_resources）、风险确认规则（存在 AgentState 的
 *       permission_context 里，随会话状态一起落库）；
 *   <li>本项目自建且仅自建：用户、小组、小组成员、上传附件 —— 框架没有这几个概念。
 * </ul>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class AiAgentPlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiAgentPlatformApplication.class, args);
    }
}
