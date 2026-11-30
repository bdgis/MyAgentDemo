package com.agentplatform.web.dto;

import java.util.List;

/**
 * 用户下拉框的一项（本期免登录，前端靠它切换「我是谁」）。
 *
 * @param userId      用户ID，作为请求头 {@code X-User-Id} 回传
 * @param displayName 姓名
 * @param dept        部门
 * @param groupNames  所属小组名，前端在下拉里直接展示，方便理解「为什么能看到某些技能」
 */
public record UserOptionView(
        String userId, String displayName, String dept, List<String> groupNames) {
}
