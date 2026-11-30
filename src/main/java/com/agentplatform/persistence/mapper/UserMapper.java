package com.agentplatform.persistence.mapper;

import com.agentplatform.persistence.entity.UserEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 用户表访问（MyBatis，SQL 在 resources/mapper/UserMapper.xml） */
@Mapper
public interface UserMapper {

    /** 按 userId 查启用中的用户；不存在或未启用返回 null */
    UserEntity findEnabledById(@Param("userId") String userId);

    /** 按姓名查启用中的用户（登录页用姓名当身份，姓名上有唯一索引） */
    UserEntity findEnabledByDisplayName(@Param("displayName") String displayName);

    /** userId 是否已被占用（含已停用），注册时用来避免撞主键 */
    boolean existsById(@Param("userId") String userId);

    /** 新增用户 */
    int insert(UserEntity user);

    /** 前端下拉框用的全量启用用户列表 */
    List<UserEntity> listEnabled();
}
