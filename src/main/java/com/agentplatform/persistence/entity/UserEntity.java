package com.agentplatform.persistence.entity;

import java.time.LocalDateTime;

/**
 * 平台用户。对应自建表 ai_user。
 *
 * <p>{@code userId} 直接作为 AgentScope {@code RuntimeContext.userId}，
 * 框架据此把会话状态分桶（{@code MysqlAgentStateStore.slotId} 把 userId 折进 session_id 列）。
 */
public class UserEntity {

    private String userId;
    private String displayName;
    private String dept;
    private boolean enabled;
    private LocalDateTime createdAt;

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getDept() {
        return dept;
    }

    public void setDept(String dept) {
        this.dept = dept;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
