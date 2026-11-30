package com.agentplatform.web.dto;

/**
 * 登录请求体。
 *
 * <p>本期按需求只做「填一个名字就能进」的轻量登录：没有密码、没有验证码，
 * 名字已注册过就是登录，没注册过就是注册（见 {@code UserAuthService}）。
 *
 * @param name 姓名 / 用户名，必填，1-32 个字符
 */
public record LoginRequest(String name) {}
