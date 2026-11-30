package com.agentplatform.web.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

/**
 * 历史消息（从框架的 {@code AgentState.context} 还原，不是我们另存的一份聊天记录）。
 *
 * <p>这样做的代价是「历史」必须和框架的消息模型对齐，好处是永远不会出现
 * 「聊天界面有但模型看不到」或反之的双写不一致。
 *
 * <p><b>和实时对话同口径</b>：{@code text} 是「用户真正打的字 / 助手真正答的话」，
 * 过程性内容按发生顺序放在 {@code steps}，附件放在 {@code attachments}；
 * 实时那一路是 SSE 的 {@code process} / {@code tool_call} / {@code tool_result} 帧。
 * 前端两条路径用同一个渲染函数（{@code renderProcessTimeline}），
 * 不会出现「第一次看的样子」和「第二次看的样子」不一致。
 *
 * @param role      user / assistant / system
 * @param text      给人看的正文（不含注入给模型的附件原文块）
 * @param attachments 用户消息携带的附件，历史回显用；助手消息为空
 * @param steps     助手这一轮的执行过程，按实际发生顺序（思考 / 工具调用交替）
 * @param timestamp 消息时间（框架 Msg 的原始时间戳字符串）
 * @param awaitingConfirmation 该轮是否停在等待用户确认上
 */
public record ChatMessageView(
        String role,
        String text,
        List<AttachmentRefView> attachments,
        List<StepView> steps,
        String timestamp,
        boolean awaitingConfirmation) {

    /**
     * 执行过程的一步。
     *
     * <p>刻意做成「一个对象两种形状」而不是分两个数组：思考段和工具调用在模型那一轮里
     * 本来就是交替发生的，分成两个数组就丢了顺序，界面上也没法和实时流对齐。
     *
     * @param kind     thinking（思考文本）/ tool（工具调用）
     * @param text     思考内容，仅 {@code kind=thinking} 时有值
     * @param toolCall 工具调用及其结果，仅 {@code kind=tool} 时有值
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StepView(String kind, String text, ToolCallView toolCall) {}

    /**
     * 附件的展示引用。
     *
     * @param downloadUrl 原始文件下载地址；库里没留字节时为 null，前端就不显示下载按钮
     */
    public record AttachmentRefView(
            String attachmentId,
            String fileName,
            long sizeBytes,
            String sizeLabel,
            boolean image,
            boolean downloadable,
            String downloadUrl) {}

    /**
     * @param toolCallId 工具调用ID
     * @param toolName   工具名
     * @param title      风险目录里的中文标题，没登记则回落到工具名
     * @param reason     需要确认的理由
     * @param risky      是否登记为风险工具
     * @param state      pending / asking / allowed / submitted / finished
     * @param arguments  模型给的入参
     * @param result     工具返回文本（未执行时为 null）
     * @param denied     是否被用户拒绝
     */
    public record ToolCallView(
            String toolCallId,
            String toolName,
            String title,
            String reason,
            boolean risky,
            String state,
            Map<String, Object> arguments,
            String result,
            boolean denied) {
    }
}
