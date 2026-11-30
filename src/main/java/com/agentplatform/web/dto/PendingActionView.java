package com.agentplatform.web.dto;

import java.util.Map;

/**
 * 等待用户确认的风险操作。
 *
 * <p>{@code title} / {@code reason} 来自 {@code ToolRiskCatalog}，与拦截该工具的规则同源，
 * 保证「弹窗上写的理由」和「系统为什么拦它」一致。
 *
 * @param toolCallId 回传确认时必须带的ID
 * @param toolName   工具名
 * @param title      人话标题，例如「发起订单退款」
 * @param reason     为什么要确认
 * @param risky      是否在风险目录里登记过（true=资金/不可逆；false=未知工具，默认也要确认）
 * @param arguments  模型给出的入参，原样展示让用户能核对
 */
public record PendingActionView(
        String toolCallId,
        String toolName,
        String title,
        String reason,
        boolean risky,
        Map<String, Object> arguments) {
}
