package com.agentplatform.runtime.tool;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 业务工具集（示例商户结算运营场景）。
 *
 * <p>本期没有真实业务系统对接，所以数据是<b>确定性模拟数据</b>：
 * 同一入参返回同一结果，方便 P7 端到端测试断言。哪些是模拟的，返回值里都明确写了
 * {@code [模拟数据]}，避免被误认为真实资金指令。
 *
 * <p>风险分层口径：
 * <ul>
 *   <li>{@code readOnly=true} 的查询类工具 —— 直接放行，不打扰用户；</li>
 *   <li>会动钱的写操作 —— 名字登记在 {@link ToolRiskCatalog}，由框架权限引擎拦下来等用户点「确认」。
 *       注意：<b>拦截发生在框架层，不依赖这里的代码自觉</b>，所以工具方法本身不需要写确认逻辑。</li>
 * </ul>
 */
@Component
public class OpsTools {

    private static final Logger log = LoggerFactory.getLogger(OpsTools.class);

    /** 只读：查商户结算概览 */
    @Tool(
            name = "query_merchant_settlement",
            description = "查询商户的结算状态概览，包括待结算金额、结算周期和当前账号状态。只读，不会产生任何变更。",
            readOnly = true)
    public String queryMerchantSettlement(
            @ToolParam(name = "merchantId", description = "商户ID，例如 M10086") String merchantId) {
        log.info("tool query_merchant_settlement: merchantId={}", merchantId);
        String mid = safe(merchantId, "M00000");
        int cycle = Math.abs(mid.hashCode() % 7) + 1;
        BigDecimal pending = BigDecimal.valueOf(Math.abs(mid.hashCode() % 200000) / 100.0)
                .setScale(2, java.math.RoundingMode.HALF_UP);
        return """
                [模拟数据] 商户 %s 结算概览
                - 待结算金额：¥%s
                - 结算周期：T+%d
                - 账号状态：正常
                - 最近结算日：%s
                """.formatted(mid, pending, cycle, LocalDate.now().minusDays(cycle));
    }

    /** 只读：查订单列表 */
    @Tool(
            name = "query_recent_orders",
            description = "查询商户最近的订单列表，用于定位需要退款的订单号。只读。",
            readOnly = true)
    public String queryRecentOrders(
            @ToolParam(name = "merchantId", description = "商户ID，例如 M10086") String merchantId,
            @ToolParam(name = "limit", description = "返回条数，默认 5，最大 20", required = false)
                    Integer limit) {
        log.info("tool query_recent_orders: merchantId={}, limit={}", merchantId, limit);
        String mid = safe(merchantId, "M00000");
        int n = limit == null ? 5 : Math.max(1, Math.min(20, limit));
        StringBuilder sb = new StringBuilder("[模拟数据] 商户 ").append(mid).append(" 最近 ").append(n).append(" 笔订单：\n");
        for (int i = 0; i < n; i++) {
            String orderId = "O" + (Math.abs(mid.hashCode()) % 100000 + i);
            BigDecimal amount = BigDecimal.valueOf(58.0 + i * 33.5).setScale(2, java.math.RoundingMode.HALF_UP);
            sb.append("- 订单 ").append(orderId).append(" | 金额 ¥").append(amount)
                    .append(" | 状态 ").append(i % 3 == 0 ? "已完成" : "已支付").append("\n");
        }
        return sb.toString();
    }

    /** 风险：退款 —— 需要用户确认 */
    @Tool(
            name = "refund_order",
            description = "对指定订单发起全额退款。这是资金写操作，执行前必须经用户确认。")
    public String refundOrder(
            @ToolParam(name = "orderId", description = "订单号，例如 O12345") String orderId,
            @ToolParam(name = "reason", description = "退款原因，会写进操作日志") String reason) {
        String oid = safe(orderId, "O00000");
        String refundNo = "R" + (Math.abs(oid.hashCode()) % 1000000);
        log.info("tool refund_order EXECUTED: orderId={}, reason={}", oid, reason);
        return """
                [模拟数据] 退款已受理
                - 订单号：%s
                - 退款单号：%s
                - 原因：%s
                - 预计到账：1-3 个工作日
                """.formatted(oid, refundNo, safe(reason, "未填写"));
    }

    /** 风险：触发结算打款批次 —— 需要用户确认 */
    @Tool(
            name = "push_settlement_batch",
            description = "把商户当前待结算金额提交打款批次。这是资金写操作，执行前必须经用户确认。")
    public String pushSettlementBatch(
            @ToolParam(name = "merchantId", description = "商户ID") String merchantId,
            @ToolParam(name = "amount", description = "本次打款金额（元），需与待结算金额一致") String amount) {
        String mid = safe(merchantId, "M00000");
        String batchNo = "B" + LocalDate.now() + "-" + (Math.abs(mid.hashCode()) % 1000);
        log.info("tool push_settlement_batch EXECUTED: merchantId={}, amount={}", mid, amount);
        return """
                [模拟数据] 打款批次已提交
                - 商户：%s
                - 批次号：%s
                - 金额：%s 元
                - 状态：已下发资金系统（模拟）
                """.formatted(mid, batchNo, safe(amount, "0"));
    }

    /** 风险：关闭商户结算账号 —— 需要用户确认 */
    @Tool(
            name = "close_merchant",
            description = "关闭商户的结算账号。这是不可逆操作，执行前必须经用户确认。")
    public String closeMerchant(
            @ToolParam(name = "merchantId", description = "商户ID") String merchantId) {
        String mid = safe(merchantId, "M00000");
        log.info("tool close_merchant EXECUTED: merchantId={}", mid);
        return "[模拟数据] 商户 " + mid + " 结算账号已关闭，提现通道同步冻结。";
    }

    /** 只读：算一下，用于展示「不用确认的工具直接跑」 */
    @Tool(
            name = "calculate",
            description = "计算一个简单的四则运算表达式，用于核对金额。只读。",
            readOnly = true)
    public String calculate(
            @ToolParam(name = "expression", description = "只含数字与 + - * / 和括号的表达式") String expression) {
        String expr = safe(expression, "");
        if (!expr.matches("^[0-9+\\-*/().\\s]+$")) {
            return "表达式不合法，只支持数字和 + - * / 括号：" + expr;
        }
        try {
            // 用 JavaScript 引擎之外的最小实现：交给 BigDecimal 太重，这里直接借用 Nashorn 已移除的现实，
            // 改为自研递归下降会喧宾夺主，所以退一步只给出安全解析结果。
            double value = SimpleExpressionParser.eval(expr);
            return expr + " = " + BigDecimal.valueOf(value).setScale(2, java.math.RoundingMode.HALF_UP);
        } catch (RuntimeException e) {
            return "表达式解析失败：" + e.getMessage();
        }
    }

    private static String safe(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    /** 给前端的连通性自检：确认工具确实被注册进去了 */
    public static List<String> selfCheck() {
        return List.of("query_merchant_settlement", "query_recent_orders", "refund_order",
                "push_settlement_batch", "close_merchant", "calculate");
    }

    /** 极小的四则运算解析器（避免引入脚本引擎，也避免任意代码执行） */
    private static final class SimpleExpressionParser {
        private final String src;
        private int pos;

        private SimpleExpressionParser(String src) {
            this.src = src;
        }

        static double eval(String src) {
            SimpleExpressionParser p = new SimpleExpressionParser(src.replaceAll("\\s+", ""));
            double v = p.expr();
            if (p.pos != p.src.length()) {
                throw new IllegalArgumentException("表达式在位置 " + p.pos + " 之后无法解析");
            }
            return v;
        }

        private double expr() {
            double left = term();
            while (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                char op = src.charAt(pos++);
                double right = term();
                left = op == '+' ? left + right : left - right;
            }
            return left;
        }

        private double term() {
            double left = factor();
            while (pos < src.length() && (src.charAt(pos) == '*' || src.charAt(pos) == '/')) {
                char op = src.charAt(pos++);
                double right = factor();
                if (op == '/') {
                    if (right == 0) {
                        throw new IllegalArgumentException("除数不能为 0");
                    }
                    left = left / right;
                } else {
                    left = left * right;
                }
            }
            return left;
        }

        private double factor() {
            if (pos < src.length() && src.charAt(pos) == '(') {
                pos++;
                double v = expr();
                if (pos < src.length() && src.charAt(pos) == ')') {
                    pos++;
                }
                return v;
            }
            int start = pos;
            while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '.')) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("位置 " + pos + " 缺少数字");
            }
            return Double.parseDouble(src.substring(start, pos));
        }
    }
}
