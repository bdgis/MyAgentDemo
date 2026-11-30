package com.agentplatform.persistence.entity;

import java.time.LocalDateTime;

/**
 * 会话附件。对应自建表 ai_attachment。
 *
 * <p>两条口径：
 * <ul>
 *   <li><b>{@code binaryContent} 一律保留</b>：图片要用 {@code DataBlock + Base64Source} 交给多模态模型，
 *       文档要留作「当时喂给模型的是哪份文件」的审计凭据（也支持日后重解析）；</li>
 *   <li><b>文档另存 {@code textContent}</b> 抽取文本，对话注入只用它，不必每轮重新解析 PDF/Word。</li>
 * </ul>
 *
 * <p>注意按 ID 批量读取（对话路径）时 {@code binaryContent} 是 null —— 字节走
 * {@code AttachmentMapper#findBinaryOnly} 按需单取，所以判断是否为图片不能依赖这个字段。
 */
public class AttachmentEntity {

    /** 解析成功 */
    public static final String PARSE_PARSED = "PARSED";
    /** 格式不支持抽取（如图片、压缩包） */
    public static final String PARSE_UNSUPPORTED = "UNSUPPORTED";
    /** 解析失败 */
    public static final String PARSE_FAILED = "FAILED";

    private String attachmentId;
    private String sessionId;
    private String userId;
    private String fileName;
    private String contentType;
    private long sizeBytes;
    private String sha256;
    private String textContent;
    private byte[] binaryContent;
    /**
     * 库里是否留有原始字节 —— <b>不是表列</b>，是查询里
     * {@code (binary_content IS NOT NULL) AS has_binary} 算出来的投影。
     *
     * <p>存在的意义：前端要按「能不能下载原文件」决定要不要显示下载按钮，
     * 但列表/对话路径不能为此把 longblob 读进内存。
     */
    private boolean hasBinary;
    /**
     * 抽取文本的字数 —— <b>同样不是表列</b>，是查询里 {@code CHAR_LENGTH(text_content) AS text_chars}
     * 算出来的投影。
     *
     * <p>列表路径为了不把 mediumtext 读进内存，不取 {@code textContent} 本身，但「已抽取多少字」
     * 是用户判断「文件是不是真被读进去了」的有用信息，所以在库里数长度。
     * 该字段为 null 时，调用方应回退到 {@code textContent} 的实际长度。
     */
    private Integer textChars;
    private boolean textTruncated;
    private String parseStatus;
    private String errorMessage;
    private LocalDateTime createdAt;

    public String getAttachmentId() {
        return attachmentId;
    }

    public void setAttachmentId(String attachmentId) {
        this.attachmentId = attachmentId;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public void setSizeBytes(long sizeBytes) {
        this.sizeBytes = sizeBytes;
    }

    public String getSha256() {
        return sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256;
    }

    public String getTextContent() {
        return textContent;
    }

    public void setTextContent(String textContent) {
        this.textContent = textContent;
    }

    public byte[] getBinaryContent() {
        return binaryContent;
    }

    public void setBinaryContent(byte[] binaryContent) {
        this.binaryContent = binaryContent;
    }

    public boolean isHasBinary() {
        return hasBinary;
    }

    public void setHasBinary(boolean hasBinary) {
        this.hasBinary = hasBinary;
    }

    public Integer getTextChars() {
        return textChars;
    }

    public void setTextChars(Integer textChars) {
        this.textChars = textChars;
    }

    public boolean isTextTruncated() {
        return textTruncated;
    }

    public void setTextTruncated(boolean textTruncated) {
        this.textTruncated = textTruncated;
    }

    public String getParseStatus() {
        return parseStatus;
    }

    public void setParseStatus(String parseStatus) {
        this.parseStatus = parseStatus;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
