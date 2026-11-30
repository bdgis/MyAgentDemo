package com.agentplatform.persistence.mapper;

import com.agentplatform.persistence.entity.OperationAuditEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 风险操作留痕的读写。
 *
 * <p>只有 {@link #upsert} 一个写入口是有意为之：确认阶段和执行阶段拿到的是同一行的不同字段，
 * 用同一个 upsert 让「后到的补齐」成为唯一语义，避免两边各写一套 SQL 导致字段互相覆盖。
 */
@Mapper
public interface OperationAuditMapper {

    /** 按 (sessionId, toolCallId) 插入或补齐一行 */
    int upsert(OperationAuditEntity record);

    /**
     * 回读某一次工具调用已有的留痕。
     *
     * <p>用于判断「执行结果到达前有没有用户决策」，从而区分用户批准和策略放行。
     */
    OperationAuditEntity findByToolCall(
            @Param("sessionId") String sessionId, @Param("toolCallId") String toolCallId);

    /** 某用户最近的留痕，用于交付验证与后续接审计页面 */
    List<OperationAuditEntity> listRecentByUser(
            @Param("userId") String userId, @Param("limit") int limit);

    /** 某会话的留痕（会话详情页可展开看「这一轮动过哪些钱」） */
    List<OperationAuditEntity> listBySession(
            @Param("sessionId") String sessionId, @Param("userId") String userId);

    /** 删会话时一并清理，避免留下无人可见的孤儿行 */
    int deleteBySession(@Param("sessionId") String sessionId, @Param("userId") String userId);
}
