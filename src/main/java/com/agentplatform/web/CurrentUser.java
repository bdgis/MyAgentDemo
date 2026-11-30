package com.agentplatform.web;

/**
 * 当前登录用户（由请求头 {@code X-User-Id} 解析，见 {@link CurrentUserArgumentResolver}）。
 *
 * <p>本期是「登录页只填姓名」的轻量登录：前端调 {@code POST /api/auth/login} 拿到服务端下发的
 * {@code userId}，存在 localStorage 里，之后每个请求都带上请求头 {@code X-User-Id}。
 * 所以身份仍然是客户端声明的（没有密码/票据），但<b>所有权限判定都以服务端解析出来的 userId 为准</b>，
 * 前端传什么 body 都不影响能看到哪些技能。
 * 换成真实 SSO/BUC 时只需要改 {@link CurrentUserArgumentResolver} 的取值来源，
 * Controller 与 Service 层一行都不用动。
 *
 * @param userId      用户ID，作为 AgentScope 的 RuntimeContext.userId
 * @param displayName 展示名
 */
public record CurrentUser(String userId, String displayName) {
}
