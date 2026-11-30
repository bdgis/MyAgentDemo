package com.agentplatform.web.dto;

/**
 * 附件在接口层的表示。
 *
 * <p>刻意不返回文件字节：原文/图片统一走 {@code /api/attachments/{id}/raw} 按需取，
 * 这个对象只承载元信息，避免列表接口把 longblob 整批带进响应。
 *
 * @param attachmentId 附件ID，发消息时带回来
 * @param fileName     原始文件名
 * @param contentType  MIME
 * @param sizeBytes    字节数
 * @param sizeLabel    给人看的体积，例如 1.2 MB
 * @param isImage      是否图片（图片走多模态，文档走文本抽取）
 * @param parseStatus  PARSED / UNSUPPORTED / FAILED
 * @param parseMessage 解析情况说明，前端直接展示
 * @param textChars    抽取出的字符数
 * @param truncated    正文是否被截断
 * @param hasBinary    库里是否留有原始字节 —— 决定前端给不给「下载原文」按钮
 * @param createdAt    ISO-8601
 */
public record AttachmentView(
        String attachmentId,
        String fileName,
        String contentType,
        long sizeBytes,
        String sizeLabel,
        boolean isImage,
        String parseStatus,
        String parseMessage,
        int textChars,
        boolean truncated,
        boolean hasBinary,
        String createdAt) {

    public static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
