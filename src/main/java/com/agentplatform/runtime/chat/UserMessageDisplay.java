package com.agentplatform.runtime.chat;

import io.agentscope.core.message.Msg;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 用户消息「给模型看的」和「给人看的」是两回事，这里负责把后者随消息一起存下来。
 *
 * <p><b>为什么需要这个类</b>：为了让模型读懂文件，服务端会把抽取出的正文拼进用户消息
 * （{@code 【附件：xx.pdf｜共抽取 313 字】\n<<<ATTACHMENT_START … ATTACHMENT_END>>>}）。
 * 框架的会话上下文里只有这一条消息，历史接口原先直接取 {@code Msg.getTextContent()}，
 * 于是「刚发出去」只显示一个附件名、「回头翻记录」却把内部注入原文整段摊在界面上 ——
 * 用户看到的自己的话，和当初打的字不一样。
 *
 * <p><b>做法</b>：发送时把「用户真正输入的文本 + 附件清单（含能不能下载）」写进
 * {@code Msg.metadata}。框架的 {@code Msg} 是 {@code State}，{@code metadata} 带
 * {@code @JsonProperty} 会原样序列化进 {@code agentscope_sessions}，
 * 所以这份展示数据是跟着会话一起持久化的，不需要额外的表，也不会和上下文对不上。
 *
 * <p><b>兜底</b>：这套机制之前入库的历史消息没有 metadata，靠 {@link #stripInjected}
 * 按同一组分隔符把注入块摘掉。宁可少显示一个附件 chip，也不能把内部原文显示出来。
 */
public final class UserMessageDisplay {

    /** metadata 里的键名，刻意带平台前缀，避免和框架自己用的键（如 confirm_results）撞 */
    public static final String METADATA_KEY = "platformDisplay";

    /** 注入块的起止标记，和 AttachmentService/ChatService 拼 prompt 时用的完全一致 */
    private static final String INJECT_START = "<<<ATTACHMENT_START";
    private static final String INJECT_END = "ATTACHMENT_END>>>";

    /** 【附件：…】提示行 + 紧跟其后的注入块，整段都是给模型看的，人不该看到 */
    private static final Pattern INJECTED_BLOCK = Pattern.compile(
            "\\n?【附件：[^】]*】\\s*" + Pattern.quote(INJECT_START) + "[\\s\\S]*?" + Pattern.quote(INJECT_END) + "\\n?");

    /** 只有提示行、没有注入块的情况（图片、或图片理解被关闭时的降级说明） */
    private static final Pattern ATTACHMENT_HINT_LINE = Pattern.compile("\\n?【附件：[^】]*】\\n?");

    private UserMessageDisplay() {}

    /**
     * 附件在界面上的样子。
     *
     * @param downloadable 库里是否真的留有原始字节 —— 只有为 true 时才给下载按钮，
     *                     点了下载不了比根本不显示按钮更糟
     */
    public record AttachmentRef(
            String attachmentId,
            String fileName,
            long sizeBytes,
            boolean image,
            boolean downloadable) {}

    /** 一条用户消息的展示形态 */
    public record Display(String text, List<AttachmentRef> attachments) {
        public boolean hasAttachments() {
            return attachments != null && !attachments.isEmpty();
        }
    }

    /**
     * 组装要写进 {@code Msg.metadata} 的值。
     *
     * <p>只放 Jackson 能稳定往返的基础类型（String / Number / Boolean / Map / List），
     * 不放自定义对象：框架的会话序列化走的是通用 ObjectMapper，塞复杂类型会在读回来时变成
     * {@code LinkedHashMap} 之外的形状，反而更难处理。
     */
    public static Map<String, Object> metadataValue(String userText, List<AttachmentRef> refs) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("text", userText == null ? "" : userText);
        List<Map<String, Object>> attachments = new ArrayList<>();
        for (AttachmentRef ref : refs == null ? List.<AttachmentRef>of() : refs) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("attachmentId", ref.attachmentId());
            one.put("fileName", ref.fileName());
            one.put("sizeBytes", ref.sizeBytes());
            one.put("image", ref.image());
            one.put("downloadable", ref.downloadable());
            attachments.add(one);
        }
        value.put("attachments", attachments);
        return Map.of(METADATA_KEY, value);
    }

    /** 读回展示数据；老消息没有这份数据时返回 empty，由调用方走 {@link #stripInjected} */
    @SuppressWarnings("unchecked")
    public static Optional<Display> from(Msg msg) {
        if (msg == null || msg.getMetadata() == null) {
            return Optional.empty();
        }
        Object raw = msg.getMetadata().get(METADATA_KEY);
        if (!(raw instanceof Map<?, ?> map)) {
            return Optional.empty();
        }
        Object text = map.get("text");
        Object attachments = map.get("attachments");
        List<AttachmentRef> refs = new ArrayList<>();
        if (attachments instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> one) {
                    refs.add(
                            new AttachmentRef(
                                    str(one.get("attachmentId")),
                                    str(one.get("fileName")),
                                    num(one.get("sizeBytes")),
                                    Boolean.TRUE.equals(one.get("image")),
                                    Boolean.TRUE.equals(one.get("downloadable"))));
                }
            }
        }
        // 只有「有正文」或「有附件」才算拿到展示数据，否则不如走兜底逻辑
        if ((text == null || String.valueOf(text).isBlank()) && refs.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Display(text == null ? "" : String.valueOf(text), refs));
    }

    /**
     * 兜底：把注入给模型的附件块从显示文本里摘掉。
     *
     * <p>给「这套机制上线之前已经入库的历史消息」用。它们没有 metadata，只能按标记剥。
     * 摘完如果什么都不剩，说明用户当时只发了文件没写字，返回空串让调用方只显示附件。
     */
    public static String stripInjected(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String cleaned = INJECTED_BLOCK.matcher(text).replaceAll("\n");
        cleaned = ATTACHMENT_HINT_LINE.matcher(cleaned).replaceAll("\n");
        // 只发附件没写字时，服务端会替它补一句占位问题，那句也不该出现在界面上
        cleaned = cleaned.replace("请阅读我上传的文件并等待我的问题。", "");
        return cleaned.strip();
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static long num(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }
}
