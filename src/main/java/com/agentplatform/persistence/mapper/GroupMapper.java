package com.agentplatform.persistence.mapper;

import com.agentplatform.persistence.entity.GroupEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 小组与小组成员访问（skill 按小组授权依赖这里） */
@Mapper
public interface GroupMapper {

    List<GroupEntity> listAll();

    /** 查某用户所属的全部小组ID —— skill 可见性过滤的核心查询 */
    List<String> listGroupIdsByUser(@Param("userId") String userId);

    /** 查某小组成员，用于技能管理页展示「授权给了谁」 */
    List<String> listUserIdsByGroup(@Param("groupId") String groupId);

    GroupEntity findById(@Param("groupId") String groupId);
}
