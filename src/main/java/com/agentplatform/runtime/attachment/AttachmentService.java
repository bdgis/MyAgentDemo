package com.agentplatform.runtime.attachment;

import com.agentplatform.common.BizErrorCode;
import com.agentplatform.common.BizException;
import com.agentplatform.config.AgentPlatformProperties;
import com.agentplatform.persistence.entity.AttachmentEntity;
import com.agentplatform.persistence.mapper.AttachmentMapper;
import com.agentplatform.web.dto.AttachmentView;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 会话附件：上传、解析、回读。
 *
 * <p>落库口径（{@code ai_attachment}）：
 * <ul>
 *   <li><b>所有附件都存 {@code binary_content} 原始字节</b>：图片是为了交给多模态模型，
 *       文档是为了可追溯——「当初喂给模型的那份文件」本身是审计证据。抽取口径改了、
 *       或者抽取被上限截断过，只有留着原文才可能重新解析；</li>
 *   <li>文档另外存 {@code text_content}（抽取出的纯文本），对话注入时只用它，
 *       避免每轮都重新解析 PDF/Word；</li>
 *   <li>读取分两种姿势：批量按 ID 取元信息 + 抽取文本（<b>不取字节</b>，只带 {@code has_binary}
 *       和 {@code text_chars} 两列库内投影，前者决定给不给下载按钮、后者用来显示抽了多少字），
 *       字节走 {@link #imageBase64} 单个懒加载，所以一个 20MB 的 PDF 不会白白进堆；</li>
 *   <li>所有附件都记 {@code sha256}，同一会话重复上传能在前端提示「已传过」。</li>
 * </ul>
 *
 * <p>附件绑定在 sessionId 上而不是消息上：前端是「先传文件、再发文字」的两步交互，
 * 发消息时把 attachmentIds 带过来即可，不需要中间态记录。
 *
 * <p><b>容量口径</b>：单文件上限 20MB（与 {@code spring.servlet.multipart.max-file-size} 一致），
 * 按 1 万份附件算约 200GB。真到那个量级应把 {@code binary_content} 迁到对象存储、
 * 库里只留引用，表结构和读取入口都已经按这个方向分开了。
 */
@Service
public class AttachmentService {

    private static final Logger log = LoggerFactory.getLogger(AttachmentService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    /** 与 application.yml 的 spring.servlet.multipart.max-file-size 保持一致 */
    private static final long MAX_BYTES = 20L * 1024 * 1024;

    private final AttachmentMapper attachmentMapper;
    private final DocumentTextExtractor extractor;
    private final AgentPlatformProperties properties;

    public AttachmentService(
            AttachmentMapper attachmentMapper,
            DocumentTextExtractor extractor,
            AgentPlatformProperties properties) {
        this.attachmentMapper = attachmentMapper;
        this.extractor = extractor;
        this.properties = properties;
    }

    /** 上传并解析一个附件 */
    public AttachmentView upload(String userId, String sessionId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException(BizErrorCode.ATTACHMENT_FORMAT_UNSUPPORTED, "文件是空的");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new BizException(
                    BizErrorCode.ATTACHMENT_TOO_LARGE,
                    String.format(
                            "文件 %s 超过 %s 上限",
                            file.getOriginalFilename() == null ? "上传文件" : file.getOriginalFilename(),
                            AttachmentView.humanSize(MAX_BYTES)));
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw new BizException(BizErrorCode.INTERNAL_ERROR, "读取上传文件失败：" + e.getMessage());
        }
        String fileName = safeName(file.getOriginalFilename());
        String contentType = file.getContentType();
        String ext = extractor.extension(fileName, contentType);
        boolean isImage = extractor.isImage(ext, contentType);

        AttachmentEntity entity = new AttachmentEntity();
        entity.setAttachmentId(UUID.randomUUID().toString().replace("-", ""));
        entity.setSessionId(sessionId);
        entity.setUserId(userId);
        entity.setFileName(fileName);
        entity.setContentType(contentType == null ? guessMime(ext) : contentType);
        entity.setSizeBytes(bytes.length);
        entity.setSha256(sha256(bytes));
        entity.setCreatedAt(LocalDateTime.now());
        // 原始字节一律保留：图片要给多模态模型，文档要留作「当时喂了什么」的证据
        entity.setBinaryContent(bytes);

        if (isImage) {
            entity.setParseStatus(AttachmentEntity.PARSE_UNSUPPORTED);
            entity.setTextTruncated(false);
            entity.setErrorMessage(
                    properties.getDashscope().isVisionEnabled()
                            ? null
                            : "当前服务未开启图片理解，该图片不会进入模型上下文");
        } else {
            DocumentTextExtractor.Extracted extracted =
                    extractor.extract(fileName, contentType, bytes, properties.getAttachment().getMaxTextChars());
            entity.setTextContent(extracted.text());
            entity.setParseStatus(extracted.parseStatus());
            entity.setTextTruncated(extracted.truncated());
            if (AttachmentEntity.PARSE_FAILED.equals(extracted.parseStatus())) {
                entity.setErrorMessage("未能从该文件抽取到文本");
            }
        }
        attachmentMapper.insert(entity);
        log.info(
                "Attachment stored: id={}, session={}, name={}, status={}, bytes={}",
                entity.getAttachmentId(),
                sessionId,
                fileName,
                entity.getParseStatus(),
                bytes.length);
        return toView(entity);
    }

    /** 会话附件列表（不含字节，用于历史回显） */
    public List<AttachmentView> listBySession(String userId, String sessionId) {
        List<AttachmentEntity> list = attachmentMapper.listBySession(sessionId, userId);
        return list == null ? List.of() : list.stream().map(this::toView).toList();
    }

    /**
     * 取消息要携带的附件（含抽取正文，不含字节）。
     *
     * <p>越权防护有两层：SQL 里按 user_id 过滤（换人的附件根本查不出来），
     * 查出来的再校验 session_id —— 别人的 id 一律表现为「不存在」。
     *
     * <p>多附件的三条口径：
     * <ul>
     *   <li>数量上限 {@code max-per-message}，超了报错，让前端提示用户减少选择；</li>
     *   <li>按用户传来的顺序重排，模型读到的先后与上传时的直觉一致；</li>
     *   <li>抽取文本总量上限 {@code max-total-chars-per-message}，超了同样报错——
     *       <b>不做静默截断</b>：悄悄少喂内容会让模型给出错误结论，比直接失败更难排查。</li>
     * </ul>
     */
    public List<AttachmentEntity> loadForChat(String userId, String sessionId, List<String> attachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return List.of();
        }
        List<String> distinct = attachmentIds.stream().filter(id -> id != null && !id.isBlank()).distinct().toList();
        if (distinct.isEmpty()) {
            return List.of();
        }
        int maxPerMessage = properties.getAttachment().getMaxPerMessage();
        if (distinct.size() > maxPerMessage) {
            throw new BizException(
                    BizErrorCode.ATTACHMENT_COUNT_EXCEEDED,
                    String.format("一条消息最多附带 %d 个附件，当前选择了 %d 个", maxPerMessage, distinct.size()));
        }
        List<AttachmentEntity> found = attachmentMapper.listByIds(distinct, userId);
        if (found.size() != distinct.size()) {
            List<String> foundIds = found.stream().map(AttachmentEntity::getAttachmentId).toList();
            List<String> missing = distinct.stream().filter(id -> !foundIds.contains(id)).toList();
            throw new BizException(
                    BizErrorCode.ATTACHMENT_NOT_FOUND,
                    "附件 " + String.join("、", missing) + " 不存在、不属于你，或不属于当前会话");
        }
        for (AttachmentEntity e : found) {
            if (!sessionId.equals(e.getSessionId())) {
                throw new BizException(
                        BizErrorCode.ATTACHMENT_NOT_FOUND, "附件 " + e.getFileName() + " 不属于当前会话");
            }
        }
        Map<String, AttachmentEntity> byId = new HashMap<>();
        for (AttachmentEntity e : found) {
            byId.put(e.getAttachmentId(), e);
        }
        // 上面的校验保证了这里每个 id 都取得到值
        List<AttachmentEntity> ordered = distinct.stream().map(byId::get).toList();

        int maxTotalChars = properties.getAttachment().getMaxTotalCharsPerMessage();
        List<AttachmentEntity> overBudget = new ArrayList<>();
        long totalChars = 0;
        for (AttachmentEntity e : ordered) {
            totalChars += textCharsOf(e);
            if (totalChars > maxTotalChars) {
                overBudget.add(e);
            }
        }
        if (!overBudget.isEmpty()) {
            throw new BizException(
                    BizErrorCode.ATTACHMENT_TOTAL_TOO_LARGE,
                    String.format(
                            "这些附件共 %d 字，超过单条消息 %d 字上限，请把 %s 单独发一轮",
                            totalChars,
                            maxTotalChars,
                            String.join("、", overBudget.stream().map(AttachmentEntity::getFileName).toList())));
        }
        return ordered;
    }

    /** 删除会话时清理它的附件 */
    public int deleteBySession(String userId, String sessionId) {
        return attachmentMapper.deleteBySession(sessionId, userId);
    }

    /**
     * 附件原始字节，用于图片预览与原文下载；只允许属主读取。
     *
     * <p>现在图片和文档都保留原始字节。只有「原始字节一律入库」之前上传的旧文档行会缺字节，
     * 那种情况明确报出来让用户重传，而不是返回一个空响应。
     */
    public AttachmentEntity loadRaw(String userId, String attachmentId) {
        AttachmentEntity entity = attachmentMapper.findById(attachmentId);
        if (entity == null || !entity.getUserId().equals(userId)) {
            throw new BizException(BizErrorCode.ATTACHMENT_NOT_FOUND);
        }
        if (entity.getBinaryContent() == null || entity.getBinaryContent().length == 0) {
            throw new BizException(BizErrorCode.ATTACHMENT_NOT_FOUND, "该附件没有可读取的原始文件，请重新上传");
        }
        return entity;
    }

    /**
     * 附件原始字节 → base64，供多模态模型使用。
     *
     * <p>{@link #loadForChat} 返回的实体故意不带字节，所以这里按 ID 单独取一次；
     * 取不到（改造前上传的旧数据没留字节）返回 null，由调用方降级成「不送入模型」而不是报错。
     */
    public String imageBase64(String attachmentId) {
        // 注意这里必须是「返回实体」而不是返回 byte[]，原因见 AttachmentMapper#findBinaryOnly
        AttachmentEntity withBinary = attachmentMapper.findBinaryOnly(attachmentId);
        byte[] bytes = withBinary == null ? null : withBinary.getBinaryContent();
        return bytes == null || bytes.length == 0 ? null : Base64.getEncoder().encodeToString(bytes);
    }

    /** 图片给模型用的 MIME；拿不到就返回 null，调用方跳过该附件 */
    public String imageMediaTypeOf(AttachmentEntity entity) {
        return extractor.imageMediaType(entity.getFileName(), entity.getContentType());
    }

    public AttachmentView toView(AttachmentEntity entity) {
        String ext = extractor.extension(entity.getFileName(), entity.getContentType());
        boolean isImage = extractor.isImage(ext, entity.getContentType());
        int chars = textCharsOf(entity);
        // 列表查询走 has_binary 投影；刚上传或 findById 的路径字节就在对象上，按实际值判断
        boolean hasBinary = entity.isHasBinary()
                || (entity.getBinaryContent() != null && entity.getBinaryContent().length > 0);
        return new AttachmentView(
                entity.getAttachmentId(),
                entity.getFileName(),
                entity.getContentType(),
                entity.getSizeBytes(),
                AttachmentView.humanSize(entity.getSizeBytes()),
                isImage,
                entity.getParseStatus(),
                parseMessage(entity, isImage, chars),
                chars,
                entity.isTextTruncated(),
                hasBinary,
                entity.getCreatedAt() == null ? null : entity.getCreatedAt().format(TS));
    }

    /**
     * 附件抽取正文的字数。
     *
     * <p>两种读取姿势都要能算出来：上传/详情路径 {@code textContent} 就在对象上；
     * 列表路径不捞全文，只有 {@code CHAR_LENGTH(text_content)} 的投影值。
     */
    private static int textCharsOf(AttachmentEntity entity) {
        if (entity.getTextContent() != null) {
            return entity.getTextContent().length();
        }
        return entity.getTextChars() == null ? 0 : entity.getTextChars();
    }

    private String parseMessage(AttachmentEntity entity, boolean isImage, int chars) {
        if (isImage) {
            return properties.getDashscope().isVisionEnabled()
                    ? "图片将交给视觉模型理解"
                    : "图片理解未开启，本次不会送入模型";
        }
        if (AttachmentEntity.PARSE_PARSED.equals(entity.getParseStatus())) {
            return "已抽取 " + chars + " 字" + (entity.isTextTruncated() ? "（超出上限已截断）" : "");
        }
        if (AttachmentEntity.PARSE_FAILED.equals(entity.getParseStatus())) {
            return entity.getErrorMessage() == null ? "解析失败" : entity.getErrorMessage();
        }
        return "未抽取文本";
    }

    private static String safeName(String original) {
        if (original == null || original.isBlank()) {
            return "unnamed";
        }
        String name = original.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        name = slash >= 0 ? name.substring(slash + 1) : name;
        name = name.replaceAll("[\\r\\n\\t]", " ").trim();
        return name.isEmpty() ? "unnamed" : (name.length() > 200 ? name.substring(0, 200) : name);
    }

    private static String guessMime(String ext) {
        return switch (ext) {
            case "pdf" -> "application/pdf";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "md", "markdown" -> "text/markdown";
            case "csv" -> "text/csv";
            case "json" -> "application/json";
            default -> "application/octet-stream";
        };
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b & 0xff));
            }
            return hex.toString();
        } catch (Exception e) {
            // sha256 只是去重提示，不可用时留空即可，不能因此让上传失败
            log.warn("SHA-256 计算失败: {}", e.getMessage());
            return null;
        }
    }
}
