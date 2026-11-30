package com.agentplatform.runtime.skill;

import com.agentplatform.common.BizErrorCode;
import com.agentplatform.common.BizException;
import com.agentplatform.persistence.entity.GroupEntity;
import com.agentplatform.persistence.entity.UserEntity;
import com.agentplatform.persistence.mapper.GroupMapper;
import com.agentplatform.persistence.mapper.UserMapper;
import com.agentplatform.web.dto.SkillDetailView;
import com.agentplatform.web.dto.SkillSummaryView;
import com.agentplatform.web.dto.SkillUpsertRequest;
import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.util.SkillUtil;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 技能管理业务层：上传 / 修改 / 删除 / 列表 / 详情。
 *
 * <p>存储完全走框架的 {@code MysqlSkillRepository}（表 {@code agentscope_skills} +
 * {@code agentscope_skill_resources}），权限元数据写进框架已有的 {@code metadata_json} 列，
 * 因此本类不建表、不写 SQL、不给框架表加列。
 *
 * <p>两条硬性规则：
 * <ol>
 *   <li><b>重名报错</b>：技能名全局唯一，重复直接 409，不做自动加后缀这种「悄悄改掉用户输入」的事；</li>
 *   <li><b>可见即可用</b>：列表过滤和 Agent 运行时过滤共用 {@link SkillVisibilityPolicy}，
 *       不存在「页面上看不到但模型能用」的缝隙。</li>
 * </ol>
 */
@Service
public class SkillService {

    private static final Logger log = LoggerFactory.getLogger(SkillService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    /**
     * 技能名的唯一口径：DTO 注解和服务端二次校验共用同一条规则。
     *
     * <p>排除点号与路径分隔符，是因为框架会把技能名当目录/主键用，必须挡住 {@code ../} 这类取值。
     */
    private static final Pattern NAME_PATTERN =
            Pattern.compile("^[\\u4e00-\\u9fa5A-Za-z0-9_-]{1,64}$");

    /** zip 技能包的主文件名，框架按它定位技能正文 */
    private static final String SKILL_FILE = "SKILL.md";

    /** 规整 zip 时统一挂到的根目录名（框架要求所有条目共享同一个根目录） */
    private static final String ZIP_ROOT = "skill";

    /** 技能包条目数上限：技能是「说明文档 + 少量参考文件」，上百个文件基本是传错了 */
    private static final int MAX_ZIP_ENTRIES = 200;

    /** 技能包解压后总字节上限，防止小体积 zip 炸出巨量内容 */
    private static final long MAX_ZIP_UNCOMPRESSED_BYTES = 8L * 1024 * 1024;

    private final GroupScopedSkillRepository repository;
    private final SkillVisibilityPolicy policy;
    private final SkillAudienceResolver audienceResolver;
    private final GroupMapper groupMapper;
    private final UserMapper userMapper;

    public SkillService(
            GroupScopedSkillRepository repository,
            SkillVisibilityPolicy policy,
            SkillAudienceResolver audienceResolver,
            GroupMapper groupMapper,
            UserMapper userMapper) {
        this.repository = repository;
        this.policy = policy;
        this.audienceResolver = audienceResolver;
        this.groupMapper = groupMapper;
        this.userMapper = userMapper;
    }

    /**
     * 当前用户可见的技能列表。
     *
     * @param keyword 按名称/描述模糊过滤，可为空
     */
    public List<SkillSummaryView> list(String userId, String keyword) {
        SkillAudience audience = audienceResolver.resolve(userId);
        Map<String, String> groupNames = groupNameIndex();
        List<AgentSkill> visible = repository.visibleSkills(audience);
        List<SkillSummaryView> views = new ArrayList<>();
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        for (AgentSkill skill : visible) {
            if (!kw.isEmpty()
                    && !containsIgnoreCase(skill.getName(), kw)
                    && !containsIgnoreCase(skill.getDescription(), kw)) {
                continue;
            }
            views.add(toSummary(skill, audience, groupNames));
        }
        // 自己上传的排前面，其余按更新时间倒序，符合「刚传的马上能找到」
        views.sort(
                Comparator.comparing((SkillSummaryView v) -> !userId.equals(v.ownerUserId()))
                        .thenComparing(
                                v -> v.updatedAt() == null ? "" : v.updatedAt(), Comparator.reverseOrder()));
        return views;
    }

    /** 技能详情；不可见时按「不存在」处理，避免用来探测别人私有技能的名字 */
    public SkillDetailView detail(String userId, String name) {
        SkillAudience audience = audienceResolver.resolve(userId);
        AgentSkill skill = findVisible(name, audience);
        return SkillDetailView.of(
                toSummary(skill, audience, groupNameIndex()), skill.getSkillContent(), skill.getResources());
    }

    /** 新建技能。重名 → 409 */
    public SkillDetailView create(String userId, SkillUpsertRequest req) {
        // JSON 接口有 @Valid，文件上传路径绕过了它，所以服务端再兜一道（与 SkillUpsertRequest 的正则一致）
        if (req.name() == null || !NAME_PATTERN.matcher(req.name()).matches()) {
            throw new BizException(BizErrorCode.SKILL_NAME_INVALID);
        }
        if (req.content() == null || req.content().isBlank()) {
            throw new BizException(BizErrorCode.INVALID_REQUEST, "技能正文（SKILL.md 主体内容）不能为空");
        }
        if (repository.skillExists(req.name())) {
            throw new BizException(
                    BizErrorCode.SKILL_NAME_CONFLICT, "技能「" + req.name() + "」已存在，请换个名字");
        }
        validateGroups(req);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("name", req.name());
        metadata.put("description", req.description());
        applyPermissionMetadata(metadata, userId, req, null);

        AgentSkill skill = new AgentSkill(metadata, req.content(), req.resources(), "platform");
        try {
            repository.save(List.of(skill), false);
        } catch (IllegalStateException e) {
            // 并发下两个请求同时通过 exists 预检查时，框架的 force=false 会抛这个
            log.warn("Skill save conflict: name={}, err={}", req.name(), e.getMessage());
            throw new BizException(BizErrorCode.SKILL_NAME_CONFLICT, "技能「" + req.name() + "」刚被他人创建，请改名后再上传");
        }
        return detail(userId, req.name());
    }

    /**
     * 用上传的文件创建技能（.md / SKILL.md 或打包好的 .zip）。
     *
     * <p>解析交给框架的 {@code SkillUtil}（它会读 front-matter 里的 name/description 和 zip 内的资源文件），
     * 解析完再用 {@link #create} 落库——权限元数据由服务端覆盖写入，
     * 绝不让上传者在 SKILL.md 里自己写 {@code ownerUserId} 来冒名。
     */
    public SkillDetailView upload(
            String userId,
            String fileName,
            byte[] bytes,
            String visibility,
            List<String> groupIds) {
        if (bytes == null || bytes.length == 0) {
            throw new BizException(BizErrorCode.INVALID_REQUEST, "上传文件内容为空");
        }
        String lower = fileName == null ? "" : fileName.toLowerCase();
        AgentSkill parsed;
        try {
            if (lower.endsWith(".zip")) {
                parsed = SkillUtil.createFromZip(normalizeSkillZip(bytes), "platform");
            } else if (lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".txt")) {
                parsed = SkillUtil.createFrom(new String(bytes, StandardCharsets.UTF_8), Map.of());
            } else {
                throw new BizException(
                        BizErrorCode.SKILL_FORMAT_UNSUPPORTED,
                        "技能文件只支持 .md 或 .zip（zip 内需含 SKILL.md）");
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(
                    BizErrorCode.SKILL_FORMAT_UNSUPPORTED,
                    "技能文件解析失败：" + e.getMessage());
        }
        if (parsed.getName() == null || parsed.getName().isBlank()
                || parsed.getDescription() == null || parsed.getDescription().isBlank()) {
            throw new BizException(
                    BizErrorCode.SKILL_FORMAT_UNSUPPORTED,
                    "技能文件缺少 name / description（SKILL.md 顶部的 front-matter），无法识别是哪个技能");
        }
        SkillUpsertRequest req =
                new SkillUpsertRequest(
                        parsed.getName(),
                        parsed.getDescription(),
                        parsed.getSkillContent(),
                        parsed.getResources(),
                        visibility,
                        groupIds);
        return create(userId, req);
    }

    // ------------------------------------------------------------------
    //  zip 技能包规整
    // ------------------------------------------------------------------

    /**
     * 把用户实际打出来的各种 zip 形态整理成框架认得的那一种。
     *
     * <p>框架的 {@code SkillUtil.createFromZip} 有两条硬要求：所有条目必须在<b>同一个根目录</b>下，
     * 且 {@code SKILL.md} 必须<b>直接</b>位于该根目录。现实中常见三种包：
     * <ul>
     *   <li>{@code 技能名/SKILL.md + 资源}：Finder 右键「压缩文件夹」，本来就合规；</li>
     *   <li>{@code SKILL.md + 资源}（平铺）：进文件夹多选文件再压缩，框架会直接报
     *       "Zip entries must be under a single root directory"；</li>
     *   <li>夹杂 {@code __MACOSX/…}、{@code ._xxx}、{@code .DS_Store}：macOS 压缩时偷偷加的影子文件，
     *       会让条目「不共享同一个根目录」。</li>
     * </ul>
     *
     * <p>处理方式：以「层级最浅的 SKILL.md 所在目录」为根，丢掉根外和杂物条目，
     * 统一重新挂到 {@code skill/} 下；找不到 SKILL.md 时原样交给框架，让它报更明确的原因。
     * 顺带做条目数与解压体积上限检查，避免用户传上来的包变成 zip 炸弹。
     */
    private static byte[] normalizeSkillZip(byte[] bytes) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        long total = 0L;
        try (ZipInputStream zin =
                new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = normalizeEntryName(entry.getName());
                if (name.isEmpty() || isJunkEntry(name)) {
                    continue;
                }
                if (entries.size() >= MAX_ZIP_ENTRIES) {
                    throw new BizException(
                            BizErrorCode.SKILL_FORMAT_UNSUPPORTED,
                            "技能包内文件过多（上限 " + MAX_ZIP_ENTRIES + " 个）");
                }
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int read;
                while ((read = zin.read(chunk)) > 0) {
                    total += read;
                    if (total > MAX_ZIP_UNCOMPRESSED_BYTES) {
                        throw new BizException(
                                BizErrorCode.SKILL_FORMAT_UNSUPPORTED,
                                "技能包解压后内容过大（上限 " + MAX_ZIP_UNCOMPRESSED_BYTES / 1024 / 1024 + "MB）");
                    }
                    buf.write(chunk, 0, read);
                }
                entries.put(name, buf.toByteArray());
            }
        } catch (BizException e) {
            throw e;
        } catch (IOException | IllegalArgumentException e) {
            throw new BizException(
                    BizErrorCode.SKILL_FORMAT_UNSUPPORTED,
                    "技能包不是有效的 zip：" + describeZipError(e));
        }
        if (entries.isEmpty()) {
            throw new BizException(
                    BizErrorCode.SKILL_FORMAT_UNSUPPORTED,
                    "技能包里没有任何可读文件，请确认 zip 内含 SKILL.md");
        }

        String skillEntry = shallowestSkillEntry(entries.keySet());
        if (skillEntry == null) {
            // 没有 SKILL.md，重打包也没用，原样交给框架报「SKILL.md not found in zip content」
            return bytes;
        }
        String root =
                skillEntry.equals(SKILL_FILE)
                        ? ""
                        : skillEntry.substring(0, skillEntry.lastIndexOf('/'));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zout = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                String rel;
                if (root.isEmpty()) {
                    rel = e.getKey();
                } else if (e.getKey().startsWith(root + "/")) {
                    rel = e.getKey().substring(root.length() + 1);
                } else {
                    continue; // 根目录之外的杂物（例如 __MACOSX 之外的散落文件）
                }
                zout.putNextEntry(new ZipEntry(ZIP_ROOT + "/" + rel));
                zout.write(e.getValue());
                zout.closeEntry();
            }
        } catch (IOException e) {
            throw new BizException(
                    BizErrorCode.SKILL_FORMAT_UNSUPPORTED, "技能包重打包失败：" + e.getMessage());
        }
        log.info(
                "技能 zip 已规整：原始条目 {} 个，SKILL.md 位于「{}」，重打包后 {} 个",
                entries.size(),
                root.isEmpty() ? "(根目录平铺)" : root,
                entries.size());
        return out.toByteArray();
    }

    /** 取层级最浅的 SKILL.md 条目；只认「直接位于某个目录下」的，深层嵌套的交给框架报错 */
    private static String shallowestSkillEntry(Set<String> names) {
        String best = null;
        int bestDepth = Integer.MAX_VALUE;
        for (String name : names) {
            if (!name.equals(SKILL_FILE) && !name.endsWith("/" + SKILL_FILE)) {
                continue;
            }
            int depth = name.length() - name.replace("/", "").length();
            if (depth < bestDepth) {
                best = name;
                bestDepth = depth;
            }
        }
        return best;
    }

    /** 条目名归一：反斜杠当分隔符、去掉开头的 ./ 或 /，越界路径（含 ..）直接拒绝 */
    private static String normalizeEntryName(String raw) {
        String name = raw == null ? "" : raw.replace('\\', '/');
        while (name.startsWith("./")) {
            name = name.substring(2);
        }
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        if (name.equals("..") || name.startsWith("../") || name.contains("/../")) {
            throw new BizException(
                    BizErrorCode.SKILL_FORMAT_UNSUPPORTED, "技能包内有越界路径：" + raw);
        }
        return name;
    }

    /** macOS / Windows 打包时混进来的元数据文件，不是技能内容 */
    private static boolean isJunkEntry(String name) {
        String base = name.substring(name.lastIndexOf('/') + 1).toLowerCase();
        return name.startsWith("__MACOSX/")
                || base.startsWith("._")
                || base.equals(".ds_store")
                || base.equals("thumbs.db")
                || base.equals("desktop.ini");
    }

    /** 异常没带 message 时（zip 解析里挺常见）退回类名，别让提示语变成「：null」 */
    private static String describeZipError(Throwable e) {
        String msg = e.getMessage();
        if (msg != null && !msg.isBlank()) {
            return msg;
        }
        return e.getClass().getSimpleName() + "（文件可能不是 zip，或打包时被截断）";
    }

    /** 修改技能（含改可见范围）。只有上传者能改 */
    public SkillDetailView update(String userId, String name, SkillUpsertRequest req) {
        SkillAudience audience = requireAudience(userId);
        AgentSkill existing = findVisible(name, audience);
        requireOwner(existing, userId);
        if (!existing.getName().equals(req.name())) {
            throw new BizException(
                    BizErrorCode.SKILL_NAME_CONFLICT, "技能名称不支持修改，请新建后再删除旧的");
        }
        validateGroups(req);

        Map<String, Object> metadata = new LinkedHashMap<>(existing.getMetadata());
        metadata.put("description", req.description());
        // ownerUserId / createdAt 保持不变，只覆盖权限与更新时间
        applyPermissionMetadata(
                metadata,
                userId,
                req,
                stringValue(existing.getMetadataValue(SkillMetadataKeys.CREATED_AT)));

        AgentSkill updated =
                new AgentSkill(metadata, req.content(), req.resources(), existing.getSource());
        repository.save(List.of(updated), true);
        return detail(userId, name);
    }

    /** 删除技能。只有上传者能删 */
    public void delete(String userId, String name) {
        SkillAudience audience = requireAudience(userId);
        AgentSkill existing = findVisible(name, audience);
        requireOwner(existing, userId);
        repository.delete(name);
        log.info("Skill deleted: name={}, by={}", name, userId);
    }

    /**
     * 一致性自检：给定用户在 Agent 运行时实际能看到的技能集合。
     *
     * <p>前端「技能管理」列表和这个接口的结果必须完全一致，P7 测试就是拿这两个做 diff。
     * 这里刻意复用 {@link GroupScopedSkillRepository#visibleSkills} —— 也就是
     * {@code getAllSkills(RuntimeContext)} 的同一套代码路径。
     */
    public List<String> runtimeVisibleSkillNames(String userId) {
        List<String> names = new ArrayList<>();
        for (AgentSkill s : repository.visibleSkills(audienceResolver.resolve(userId))) {
            names.add(s.getName());
        }
        names.sort(Comparator.naturalOrder());
        return names;
    }

    // ------------------------------------------------------------------
    //  内部工具
    // ------------------------------------------------------------------

    private void applyPermissionMetadata(
            Map<String, Object> metadata, String userId, SkillUpsertRequest req, String keepCreatedAt) {
        String now = LocalDateTime.now().format(TS);
        metadata.put(SkillMetadataKeys.VISIBILITY, req.normalizedVisibility());
        metadata.put(SkillMetadataKeys.OWNER_USER_ID, userId);
        metadata.put(SkillMetadataKeys.OWNER_NAME, displayName(userId));
        metadata.put(SkillMetadataKeys.GROUP_IDS, req.normalizedGroupIds());
        metadata.put(
                SkillMetadataKeys.CREATED_AT,
                keepCreatedAt == null ? now : keepCreatedAt);
        metadata.put(SkillMetadataKeys.UPDATED_AT, now);
    }

    /** GROUP 可见性必须至少选一个真实存在的小组 */
    private void validateGroups(SkillUpsertRequest req) {
        if (!"GROUP".equals(req.normalizedVisibility())) {
            return;
        }
        List<String> groupIds = req.normalizedGroupIds();
        if (groupIds.isEmpty()) {
            throw new BizException(BizErrorCode.INVALID_REQUEST, "选择「指定小组」时至少要授权一个小组");
        }
        List<GroupEntity> all = groupMapper.listAll();
        List<String> known = all == null ? List.of() : all.stream().map(GroupEntity::getGroupId).toList();
        for (String g : groupIds) {
            if (!known.contains(g)) {
                throw new BizException(BizErrorCode.INVALID_REQUEST, "小组不存在：" + g);
            }
        }
    }

    private SkillAudience requireAudience(String userId) {
        return audienceResolver.resolve(userId);
    }

    private AgentSkill findVisible(String name, SkillAudience audience) {
        for (AgentSkill skill : repository.visibleSkills(audience)) {
            if (skill.getName().equals(name)) {
                return skill;
            }
        }
        throw new BizException(BizErrorCode.SKILL_NOT_FOUND, "技能「" + name + "」不存在，或你没有查看权限");
    }

    private void requireOwner(AgentSkill skill, String userId) {
        if (!policy.isManageable(skill, new SkillAudience(userId, audienceResolver.resolve(userId).groupIds()))) {
            throw new BizException(
                    BizErrorCode.SKILL_NOT_EDITABLE, "技能「" + skill.getName() + "」只能由上传者「"
                            + String.valueOf(policy.ownerOf(skill)) + "」修改");
        }
    }

    private SkillSummaryView toSummary(AgentSkill skill, SkillAudience audience, Map<String, String> groupNames) {
        SkillVisibility visibility = SkillVisibility.fromRaw(skill.getMetadataValue(SkillMetadataKeys.VISIBILITY));
        List<String> granted = policy.grantedGroups(skill);
        List<String> names = new ArrayList<>();
        for (String g : granted) {
            names.add(groupNames.getOrDefault(g, g));
        }
        Object ownerName = skill.getMetadataValue(SkillMetadataKeys.OWNER_NAME);
        return new SkillSummaryView(
                skill.getName(),
                skill.getDescription(),
                visibility.name(),
                visibility.displayName(),
                policy.ownerOf(skill),
                ownerName instanceof String s ? s : policy.ownerOf(skill),
                granted,
                names,
                stringValue(skill.getMetadataValue(SkillMetadataKeys.CREATED_AT)),
                stringValue(skill.getMetadataValue(SkillMetadataKeys.UPDATED_AT)),
                policy.isManageable(skill, audience),
                skill.getResources() == null ? 0 : skill.getResources().size());
    }

    private Map<String, String> groupNameIndex() {
        Map<String, String> index = new HashMap<>();
        List<GroupEntity> groups = groupMapper.listAll();
        if (groups != null) {
            for (GroupEntity g : groups) {
                index.put(g.getGroupId(), g.getName());
            }
        }
        return index;
    }

    private String displayName(String userId) {
        UserEntity user = userMapper.findEnabledById(userId);
        return user != null && user.getDisplayName() != null ? user.getDisplayName() : userId;
    }

    private static String stringValue(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static boolean containsIgnoreCase(String value, String lowerKeyword) {
        return value != null && value.toLowerCase().contains(lowerKeyword);
    }
}
