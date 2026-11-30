package com.agentplatform.persistence.mapper;

import com.agentplatform.persistence.entity.AttachmentEntity;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 会话附件访问 */
@Mapper
public interface AttachmentMapper {

    int insert(AttachmentEntity attachment);

    AttachmentEntity findById(@Param("attachmentId") String attachmentId);

    /**
     * 列表页用：不带 binary_content，避免把图片字节捞进内存。
     *
     * <p>必须同时按 userId 过滤 —— sessionId 来自客户端，不同用户可能撞同一个值。
     */
    List<AttachmentEntity> listBySession(
            @Param("sessionId") String sessionId, @Param("userId") String userId);

    /**
     * 对话时用：按 ID 批量捞元信息 + 抽取文本，<b>不含 binary_content</b>。
     *
     * <p>图片字节改成按需用 {@link #findBinaryOnly} 单取：现在文档也保留原始字节了，
     * 如果这里一并捞出来，发一条消息就要把一个 20MB 的 PDF 从 MySQL 读进堆内存，纯属浪费。
     *
     * <p>IDs 为空时调用方应提前返回。
     */
    List<AttachmentEntity> listByIds(
            @Param("attachmentIds") List<String> attachmentIds, @Param("userId") String userId);

    /**
     * 单个附件的原始字节（图片转 base64 给多模态、以及原文下载共用）。
     *
     * <p>返回的是只填了 {@code attachmentId} + {@code binaryContent} 的实体，<b>不能</b>把方法
     * 签名改成 {@code byte[]}：MyBatis 见到数组返回类型会按「多行结果集」处理
     * （{@code MapperMethod.convertToArray}），把一个 {@code byte[]} 往 {@code byte[]} 里塞，
     * 运行期直接 {@code argument type mismatch}。
     */
    AttachmentEntity findBinaryOnly(@Param("attachmentId") String attachmentId);

    /** 删除会话时清理附件，避免留下无人可见的孤儿行 */
    int deleteBySession(@Param("sessionId") String sessionId, @Param("userId") String userId);
}
