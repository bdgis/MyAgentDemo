package com.agentplatform.web.controller;

import com.agentplatform.common.Result;
import com.agentplatform.persistence.entity.AttachmentEntity;
import com.agentplatform.runtime.attachment.AttachmentService;
import com.agentplatform.runtime.chat.ChatService;
import com.agentplatform.web.CurrentUser;
import com.agentplatform.web.dto.AttachmentView;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 附件接口：先上传拿到 attachmentId，再在发消息时带上。
 *
 * <p>为什么不直接把文件塞进对话请求：对话是 SSE 流，multipart + 流式混在一个请求里前端很难处理，
 * 而且同一个文件常被连续追问复用，上传一次、多轮引用更省流量。
 *
 * <p>解析策略（服务端做，不交给模型）：txt/md/csv/json/pdf/docx/xlsx 抽文本，
 * 图片保留原始字节走多模态，其余格式明确报「暂不支持」，而不是把乱码塞进 prompt。
 */
@RestController
@RequestMapping("/api")
public class AttachmentController {

    private final AttachmentService attachmentService;
    private final ChatService chatService;

    public AttachmentController(AttachmentService attachmentService, ChatService chatService) {
        this.attachmentService = attachmentService;
        this.chatService = chatService;
    }

    /**
     * POST /api/sessions/{sessionId}/attachments —— 上传文件（multipart/form-data，字段名 file）。
     *
     * <p>新建会话还没发过消息时 sessionId 传前端自己生成的值即可，附件按 (用户, 会话) 落库，
     * 不要求会话已存在。返回的 {@code attachmentId} 在调用 /api/chat/stream 时放进 attachmentIds。
     */
    @PostMapping("/sessions/{sessionId}/attachments")
    public Result<AttachmentView> upload(
            CurrentUser user, @PathVariable String sessionId, @RequestParam("file") MultipartFile file) {
        String sid = chatService.resolveSessionId(sessionId);
        return Result.ok(attachmentService.upload(user.userId(), sid, file));
    }

    /** GET /api/sessions/{sessionId}/attachments —— 该会话已上传的文件（不含字节） */
    @GetMapping("/sessions/{sessionId}/attachments")
    public Result<List<AttachmentView>> list(CurrentUser user, @PathVariable String sessionId) {
        return Result.ok(attachmentService.listBySession(user.userId(), sessionId));
    }

    /**
     * GET /api/attachments/{attachmentId}/raw —— 取原始字节，用于图片预览和原文下载。
     *
     * <p>只有上传者本人取得到。图片和文档都保留原始字节，所以历史会话里的附件
     * 事后仍能核对「当时传给模型的到底是哪份文件」。
     *
     * @param download true 时按附件下载（{@code Content-Disposition: attachment}），默认内联预览
     */
    @GetMapping("/attachments/{attachmentId}/raw")
    public ResponseEntity<byte[]> raw(
            CurrentUser user,
            @PathVariable String attachmentId,
            @RequestParam(defaultValue = "false") boolean download) {
        AttachmentEntity entity = attachmentService.loadRaw(user.userId(), attachmentId);
        MediaType mediaType = MediaType.APPLICATION_OCTET_STREAM;
        if (entity.getContentType() != null && !entity.getContentType().isBlank()) {
            mediaType = MediaType.parseMediaType(entity.getContentType());
        }
        String disposition =
                (download ? "attachment" : "inline") + "; filename=\"" + entity.getFileName() + "\"";
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .cacheControl(CacheControl.noStore())
                .body(entity.getBinaryContent());
    }
}
