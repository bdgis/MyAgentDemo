package com.agentplatform.web.controller;

import com.agentplatform.common.Result;
import com.agentplatform.runtime.chat.ChatService;
import com.agentplatform.web.CurrentUser;
import com.agentplatform.web.dto.ChatRequest;
import com.agentplatform.web.dto.ChatSendResponse;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/**
 * 对话接口。
 *
 * <p>{@code /stream} 是前端用的流式接口，{@code /send} 是同样逻辑的同步版本，
 * 供自动化测试和「不想解析 SSE」的调用方使用 —— 两者走的是同一个 {@link ChatService}，
 * 行为（含风险确认拦截）完全一致。
 *
 * <p>响应帧见 {@link ChatService} 类注释；请求体见 {@link ChatRequest}。
 */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    /**
     * POST /api/chat/stream —— 流式对话（SSE）。
     *
     * <p>请求示例：
     * <pre>
     * POST /api/chat/stream
     * X-User-Id: u_zhangsan
     * {"sessionId":"", "message":"查下商户 M1001 的结算情况", "attachmentIds":["a_1"]}
     * </pre>
     *
     * <p>风险操作被拦下时，服务端不会执行工具，而是推一帧 {@code confirm_required} 后结束本次流；
     * 前端展示确认框，再由同一个接口带 {@code confirmations} 发第二次请求续跑。
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(
            @Valid @RequestBody ChatRequest request, CurrentUser user) {
        return chatService.stream(user.userId(), request);
    }

    /** POST /api/chat/send —— 同步对话，返回完整结果（会话ID / 文本 / 工具调用 / 待确认清单） */
    @PostMapping("/send")
    public Result<ChatSendResponse> send(@Valid @RequestBody ChatRequest request, CurrentUser user) {
        return Result.ok(chatService.send(user.userId(), request).block());
    }
}
