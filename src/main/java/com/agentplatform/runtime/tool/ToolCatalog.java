package com.agentplatform.runtime.tool;

import io.agentscope.core.tool.Tool;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 工具清单：扫描 {@link OpsTools} 上的 {@link Tool} 注解，得出「有哪些工具、哪些只读、哪些要确认」。
 *
 * <p>为什么要扫描而不是再手写一份名单：
 * 放行规则（写进框架权限引擎）和展示文案（给前端工具卡片）必须与代码同事实。
 * 手写两份列表迟早会出现「加了工具但忘了加白名单」——表现是每次调用都弹确认框，
 * 或者反过来「加了白名单但没标 readOnly」——那才是真事故。
 *
 * <p>判定口径（与 {@code PermissionMode.DEFAULT} 的白名单语义一致）：
 * <ul>
 *   <li>{@code readOnly=true} → 免确认直接执行；</li>
 *   <li>其余（含未标注的、{@code ToolRiskCatalog} 登记过的）→ 一律需要用户确认。</li>
 * </ul>
 * 也就是说「忘记标 readOnly」的后果是多做一次确认，而不是少一次确认，failure mode 是安全的。
 */
@Component
public class ToolCatalog {

    private static final Logger log = LoggerFactory.getLogger(ToolCatalog.class);

    /** 框架自带的技能加载工具，不读业务数据，必须放行，否则每轮对话都要确认一次「能不能读技能」 */
    public static final String SKILL_LOAD_TOOL = "load_skill_through_path";

    /**
     * 只读类工具的界面名称。
     *
     * <p>风险工具的中文名在 {@link ToolRiskCatalog}（那边同时提供「为什么要确认」），
     * 这里只补不需要确认的那几个，避免前端卡片上出现 query_merchant_settlement 这种英文串。
     */
    private static final Map<String, String> DISPLAY_TITLES =
            Map.of(
                    "query_merchant_settlement", "查询商户结算概览",
                    "query_recent_orders", "查询近期订单",
                    "calculate", "表达式计算",
                    SKILL_LOAD_TOOL, "加载技能");

    private final Map<String, ToolView> tools = new LinkedHashMap<>();

    public ToolCatalog(OpsTools opsTools) {
        for (Method method : opsTools.getClass().getDeclaredMethods()) {
            Tool annotation = method.getAnnotation(Tool.class);
            if (annotation == null) {
                continue;
            }
            String name = annotation.name().isBlank() ? method.getName() : annotation.name();
            boolean risky = ToolRiskCatalog.isRisky(name);
            ToolRiskCatalog.RiskyTool meta = ToolRiskCatalog.find(name);
            String title =
                    meta != null ? meta.title() : DISPLAY_TITLES.getOrDefault(name, name);
            tools.put(
                    name,
                    new ToolView(
                            name,
                            annotation.description(),
                            annotation.readOnly(),
                            risky,
                            !annotation.readOnly(),
                            title,
                            meta != null ? meta.reason() : null));
        }
        log.info(
                "Tool catalog built: total={}, autoAllow={}, needConfirm={}",
                tools.size(),
                autoAllowToolNames().size(),
                confirmToolNames().size());
    }

    /**
     * @param name            工具名（模型看到的标识）
     * @param description     工具说明（注解原文）
     * @param readOnly        是否只读
     * @param risky           是否在风险目录里登记过
     * @param requiresConfirm 本次执行是否需要用户确认
     * @param title           确认弹窗用的中文标题
     * @param confirmReason   为什么要确认
     */
    public record ToolView(
            String name,
            String description,
            boolean readOnly,
            boolean risky,
            boolean requiresConfirm,
            String title,
            String confirmReason) {
    }

    /** 全部工具，按名字排序，供 /api/tools 展示 */
    public List<ToolView> all() {
        List<ToolView> list = new ArrayList<>(tools.values());
        list.sort(Comparator.comparing(ToolView::name));
        return list;
    }

    /** 免确认名单 —— 权限引擎的 ALLOW 规则就从这里生成 */
    public List<String> autoAllowToolNames() {
        List<String> names = new ArrayList<>();
        for (ToolView view : tools.values()) {
            if (view.readOnly() && !view.risky()) {
                names.add(view.name());
            }
        }
        names.add(SKILL_LOAD_TOOL);
        names.sort(Comparator.naturalOrder());
        return names;
    }

    /** 需要确认的名单 —— 权限引擎的 ASK 规则，也是前端「风险操作」说明页的数据 */
    public List<String> confirmToolNames() {
        List<String> names = new ArrayList<>();
        for (ToolView view : tools.values()) {
            if (view.requiresConfirm()) {
                names.add(view.name());
            }
        }
        names.sort(Comparator.naturalOrder());
        return names;
    }

    /** 工具中文名，历史消息渲染时用；没登记的工具直接显示原名 */
    public String titleOf(String name) {
        ToolView view = tools.get(name);
        return view == null ? name : view.title();
    }

    /**
     * 按名字取展示信息。
     *
     * <p>框架自带的工具不在 {@code @Tool} 扫描范围内（技能加载、元工具等），这里给一个兜底视图，
     * 口径和权限引擎一致：白名单里有的算免确认，其余算需要确认，绝不把未知工具显示成「已放行」。
     */
    public ToolView viewOf(String name) {
        ToolView known = tools.get(name);
        if (known != null) {
            return known;
        }
        boolean autoAllowed = SKILL_LOAD_TOOL.equals(name);
        return new ToolView(
                name,
                "框架内置工具",
                autoAllowed,
                false,
                !autoAllowed,
                DISPLAY_TITLES.getOrDefault(name, name),
                null);
    }
}
