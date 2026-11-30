package com.agentplatform.runtime.audit;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.middleware.MiddlewareBase;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import reactor.core.publisher.Mono;

/**
 * 把「模型这一轮实际收到的 system prompt」抓下来，用于验证技能权限的<b>运行时一致性</b>。
 *
 * <p>为什么需要它：页面上技能列表过滤得再对，也只证明「接口返回」正确；
 * 真正要证明的是 <b>模型看不到越权技能</b>。本类挂在 {@code onSystemPrompt} 链的最后一环
 * （{@link #order()} 返回极小值，框架按 order 降序执行，见 {@code ReActAgent} 第 5621 行），
 * 因此拿到的是所有中间件加工完（含 {@code DynamicSkillMiddleware} 注入的技能块）之后的最终文本。
 *
 * <p>诊断接口 {@code /api/debug/skill-consistency} 把这个文本里的技能名集合
 * 与列表接口的技能名集合做 diff，两边必须完全一致。
 *
 * <p>只做观测，不修改 prompt；快照按 (userId, sessionId) 存 LRU 缓存，最多 256 条，进程重启即清空。
 */
public class SystemPromptAuditMiddleware implements MiddlewareBase {

    /** 框架渲染技能块的固定边界，见 io.agentscope.core.skill.AgentSkillPromptProvider */
    private static final Pattern SKILLS_BLOCK =
            Pattern.compile("<available_skills>(.*?)</available_skills>", Pattern.DOTALL);
    private static final Pattern SKILL_NAME = Pattern.compile("<name>(.*?)</name>", Pattern.DOTALL);
    private static final int MAX_ENTRIES = 256;

    private final Map<String, Snapshot> snapshots =
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Snapshot> eldest) {
                    return size() > MAX_ENTRIES;
                }
            };

    /**
     * @param prompt      本轮最终 system prompt
     * @param skillNames  从 prompt 里解析出的技能名（已排序）
     * @param promptChars prompt 字符数
     * @param capturedAt  抓取时间戳（毫秒）
     */
    public record Snapshot(String prompt, List<String> skillNames, int promptChars, long capturedAt) {
    }

    @Override
    public int order() {
        // 足够小 => 排在 onSystemPrompt 链最后，拿到的是完整成品
        return -1000;
    }

    @Override
    public Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String currentPrompt) {
        String prompt = currentPrompt == null ? "" : currentPrompt;
        String key = key(ctx);
        if (key != null) {
            synchronized (snapshots) {
                snapshots.put(
                        key,
                        new Snapshot(
                                prompt, parseSkillNames(prompt), prompt.length(), System.currentTimeMillis()));
            }
        }
        return Mono.just(prompt);
    }

    /** 读取某个会话最近一次真实 prompt；没抓到过返回 null */
    public Snapshot lastSnapshot(String userId, String sessionId) {
        String key = key(userId, sessionId);
        if (key == null) {
            return null;
        }
        synchronized (snapshots) {
            return snapshots.get(key);
        }
    }

    /** 从 prompt 文本里解析技能名 —— 这就是「模型实际看到的」集合 */
    public static List<String> parseSkillNames(String prompt) {
        List<String> names = new ArrayList<>();
        if (prompt == null || prompt.isEmpty()) {
            return names;
        }
        Matcher block = SKILLS_BLOCK.matcher(prompt);
        if (!block.find()) {
            return names;
        }
        Matcher name = SKILL_NAME.matcher(block.group(1));
        while (name.find()) {
            String v = name.group(1).trim();
            if (!v.isEmpty() && !names.contains(v)) {
                names.add(v);
            }
        }
        names.sort(String::compareTo);
        return names;
    }

    private static String key(RuntimeContext ctx) {
        return ctx == null ? null : key(ctx.getUserId(), ctx.getSessionId());
    }

    private static String key(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        return (userId == null ? "-" : userId) + "#" + sessionId;
    }
}
