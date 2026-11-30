package com.agentplatform.runtime.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 风险工具目录：哪些工具需要用户确认、以及确认框上该显示什么中文。
 *
 * <p>这是「一份定义，两处使用」的关键：
 * <ul>
 *   <li>{@code AgentScopeConfig} 读它来生成框架的 {@code PermissionContextState}（ASK 规则），
 *       真正拦住工具执行；</li>
 *   <li>前端确认弹窗读 {@code /api/tools/risky} 拿到标题和理由，
 *       保证用户看到的说明和系统实际拦的行为一致。</li>
 * </ul>
 *
 * <p>新增一个风险工具时只改这里 + 在 {@link OpsTools} 里实现方法即可。
 */
public final class ToolRiskCatalog {

    /**
     * @param name   工具名，必须与 {@code @Tool(name=...)} 完全一致
     * @param title  确认框标题
     * @param reason 为什么需要人工确认（给用户看的）
     */
    public record RiskyTool(String name, String title, String reason) {
    }

    private static final Map<String, RiskyTool> RISKY = new LinkedHashMap<>();

    static {
        register(new RiskyTool(
                "refund_order", "发起订单退款", "退款会真实扣减商户账户余额，且不可自动撤回"));
        register(new RiskyTool(
                "push_settlement_batch", "触发结算打款", "打款指令一旦下发即进入资金流程，无法在系统内撤销"));
        register(new RiskyTool(
                "close_merchant", "关闭商户结算账号", "关闭后商户无法发起提现，需要人工重新开通"));
    }

    private ToolRiskCatalog() {
    }

    private static void register(RiskyTool tool) {
        RISKY.put(tool.name(), tool);
    }

    /** 需要确认的工具名集合，用来生成 ASK 规则 */
    public static List<String> riskyToolNames() {
        return List.copyOf(RISKY.keySet());
    }

    /** 全部风险工具的展示信息，给前端渲染确认框 */
    public static List<RiskyTool> riskyTools() {
        return List.copyOf(RISKY.values());
    }

    /** 找不到时返回 null：未知工具按框架默认策略处理，不在这里编造文案 */
    public static RiskyTool find(String toolName) {
        return toolName == null ? null : RISKY.get(toolName);
    }

    public static boolean isRisky(String toolName) {
        return toolName != null && RISKY.containsKey(toolName);
    }
}
