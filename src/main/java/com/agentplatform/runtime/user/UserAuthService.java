package com.agentplatform.runtime.user;

import com.agentplatform.common.BizErrorCode;
import com.agentplatform.common.BizException;
import com.agentplatform.persistence.entity.GroupEntity;
import com.agentplatform.persistence.entity.UserEntity;
import com.agentplatform.persistence.mapper.GroupMapper;
import com.agentplatform.persistence.mapper.UserMapper;
import com.agentplatform.web.dto.LoginView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 登录 = 找到我，注册 = 建一个我。
 *
 * <p>本期没有密码体系（需求明确「只要用户名，不需要密码校验」），所以「姓名」就是身份的唯一键，
 * {@code ai_user.display_name} 上加了唯一索引来兜底。这意味着：
 * <ul>
 *   <li>同名第二次进来就是登录，不会重复建号；</li>
 *   <li>任何人只要知道自己名字就能登进去 —— 这是演示口径，换真实 SSO 时只需要把
 *       {@code CurrentUserArgumentResolver} 的取值来源换掉，本类之外的代码都不用动。</li>
 * </ul>
 *
 * <p>真正给用户做数据隔离的是服务端生成的 {@code userId}（同时是 AgentScope 的
 * {@code RuntimeContext.userId}），姓名只用来「找到这个 userId」，不参与权限判定。
 */
@Service
public class UserAuthService {

    /** 姓名允许中文、字母、数字、下划线、连字符、点、间隔号和普通空格，最长 32 */
    private static final Pattern NAME_PATTERN =
            Pattern.compile("^[\\u4E00-\\u9FA5A-Za-z0-9_\\-·. ]{1,32}$");

    private final UserMapper userMapper;
    private final GroupMapper groupMapper;

    public UserAuthService(UserMapper userMapper, GroupMapper groupMapper) {
        this.userMapper = userMapper;
        this.groupMapper = groupMapper;
    }

    /**
     * 姓名换身份：已存在就登录，不存在就顺手注册。
     *
     * @param rawName 前端填的原始姓名，会先 trim 并把连续空格压成一个
     */
    public LoginView loginByName(String rawName) {
        String name = normalize(rawName);
        if (name.isEmpty()) {
            throw new BizException(BizErrorCode.INVALID_REQUEST, "请先填写姓名");
        }
        if (!NAME_PATTERN.matcher(name).matches()) {
            throw new BizException(
                    BizErrorCode.INVALID_REQUEST,
                    "姓名只能用中文、字母、数字、下划线、连字符、点和空格，长度 1-32");
        }

        UserEntity existing = userMapper.findEnabledByDisplayName(name);
        if (existing != null) {
            return toView(existing, false);
        }

        UserEntity created = register(name);
        return toView(created, true);
    }

    /** 新建账号；并发下两个人同时注册同名时，让先落库的那个赢，另一个直接登录进去 */
    private UserEntity register(String name) {
        UserEntity user = new UserEntity();
        user.setUserId(generateUserId(name));
        user.setDisplayName(name);
        // 新账号没有部门，也不在任何小组 —— 所以只看得到「所有人」范围的技能，
        // 要看到小组技能得由管理员把 userId 加进 ai_group_member，这是有意的保守默认。
        user.setDept(null);
        user.setEnabled(true);
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            UserEntity raced = userMapper.findEnabledByDisplayName(name);
            if (raced != null) {
                return raced;
            }
            throw new BizException(
                    BizErrorCode.INVALID_REQUEST, "姓名「" + name + "」已被占用，请换一个或联系管理员");
        }
        return user;
    }

    /** userId 生成：英文姓名直接小写复用，中文名用 u+随机段，撞了再换一个 */
    private String generateUserId(String name) {
        String candidate = name.toLowerCase(Locale.ROOT);
        if (candidate.matches("^[a-z][a-z0-9_-]{0,31}$") && !userMapper.existsById(candidate)) {
            return candidate;
        }
        for (int i = 0; i < 8; i++) {
            String random =
                    "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
            if (!userMapper.existsById(random)) {
                return random;
            }
        }
        throw new BizException(BizErrorCode.INTERNAL_ERROR, "生成用户ID失败，请重试");
    }

    /** 用户所在小组名，登录页和技能可见性提示都读这里 */
    public List<String> groupNamesOf(String userId) {
        List<String> groupIds = groupMapper.listGroupIdsByUser(userId);
        if (groupIds == null || groupIds.isEmpty()) {
            return List.of();
        }
        Set<String> wanted = new LinkedHashSet<>(groupIds);
        List<String> names = new ArrayList<>();
        List<GroupEntity> groups = groupMapper.listAll();
        if (groups != null) {
            for (GroupEntity group : groups) {
                if (wanted.contains(group.getGroupId())) {
                    names.add(group.getName());
                }
            }
        }
        return names;
    }

    private LoginView toView(UserEntity user, boolean newAccount) {
        return new LoginView(
                user.getUserId(),
                user.getDisplayName(),
                user.getDept(),
                groupNamesOf(user.getUserId()),
                newAccount);
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().replaceAll("\\s{2,}", " ");
    }
}
