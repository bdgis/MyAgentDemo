package com.agentplatform.persistence.entity;

import java.time.LocalDateTime;

/** 小组。对应自建表 ai_group，是 skill 授权的基本单位。 */
public class GroupEntity {

    private String groupId;
    private String name;
    private LocalDateTime createdAt;

    public String getGroupId() {
        return groupId;
    }

    public void setGroupId(String groupId) {
        this.groupId = groupId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
