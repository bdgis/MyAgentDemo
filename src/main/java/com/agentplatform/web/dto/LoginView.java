package com.agentplatform.web.dto;

import java.util.List;

/**
 * 登录成功后的返回，前端拿 {@code userId} 存本地，之后每个请求都带上请求头 {@code X-User-Id}。
 *
 * @param userId      用户ID，服务端生成，是全系统隔离键
 * @param displayName 姓名
 * @param dept        部门，仅展示
 * @param groupNames  所属小组，登录后直接告诉用户「你在哪些组里」，避免技能可见性看起来随机
 * @param newAccount  true 表示这次是自动注册的新账号
 */
public record LoginView(
        String userId,
        String displayName,
        String dept,
        List<String> groupNames,
        boolean newAccount) {}
