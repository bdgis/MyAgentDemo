package com.agentplatform.runtime.model;

import io.agentscope.core.message.DataBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.Source;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

/**
 * 按「本轮上下文里有没有图片」自动选择模型的装饰器。
 *
 * <p>为什么不在 Web 层 new 两个 ReActAgent：ReActAgent 的 model 在 build 时固定，
 * 但会话状态是按 {@code (userId, sessionId)} 槽位存的。两个 Agent 共用一个槽位会互相覆盖
 * version 化的 {@code AgentState}，轻则丢上下文，重则 CAS 冲突。
 * 所以正确做法是 <b>Agent 单例 + 状态槽位单例，在 Model 这一层做路由</b>。
 *
 * <p>判定口径：只要本次要发给模型的 messages 里出现过图片 DataBlock，就走视觉模型 ——
 * 因为多轮对话里整段上下文都会重发，上一轮上传的图这一轮还要能引用。
 *
 * <p>文档类附件（PDF/Word/txt）走的是「服务端抽文本 + 注入 prompt」，不经过这里，
 * 因此绝大多数对话仍然跑在文本模型上，成本和工具调用质量都更好。
 */
public class MultimodalRoutingModel implements Model {

    private static final Logger log = LoggerFactory.getLogger(MultimodalRoutingModel.class);

    private final Model textModel;
    private final Model visionModel;
    private final boolean visionEnabled;

    public MultimodalRoutingModel(Model textModel, Model visionModel, boolean visionEnabled) {
        this.textModel = textModel;
        this.visionModel = visionModel;
        this.visionEnabled = visionEnabled && visionModel != null;
    }

    @Override
    public Flux<ChatResponse> stream(
            List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        Model target = route(messages);
        if (log.isDebugEnabled()) {
            log.debug("Model route: model={}, messages={}", target.getModelName(), messages == null ? 0 : messages.size());
        }
        return target.stream(messages, tools, options);
    }

    @Override
    public String getModelName() {
        return visionEnabled
                ? "auto(" + textModel.getModelName() + "|" + visionModel.getModelName() + ")"
                : textModel.getModelName();
    }

    @Override
    public int getContextWindowSize() {
        // 取更保守的一侧，避免压缩策略按大窗口算导致超限
        return Math.min(textModel.getContextWindowSize(), visionModel == null ? Integer.MAX_VALUE : visionModel.getContextWindowSize());
    }

    private Model route(List<Msg> messages) {
        if (!visionEnabled || messages == null) {
            return textModel;
        }
        for (Msg msg : messages) {
            if (msg != null && hasImage(msg)) {
                return visionModel;
            }
        }
        return textModel;
    }

    private boolean hasImage(Msg msg) {
        for (DataBlock block : msg.getContentBlocks(DataBlock.class)) {
            if (isImage(block.getSource())) {
                return true;
            }
        }
        return false;
    }

    private boolean isImage(Source source) {
        String mime = mediaTypeOf(source);
        return mime != null && mime.toLowerCase().startsWith("image/");
    }

    /** Base64Source 用 mediaType，URLSource 用 mimeType，这里统一取出来 */
    private static String mediaTypeOf(Source source) {
        if (source instanceof io.agentscope.core.message.Base64Source b64) {
            return b64.getMediaType();
        }
        if (source instanceof io.agentscope.core.message.URLSource url) {
            return url.getMimeType();
        }
        return null;
    }
}
