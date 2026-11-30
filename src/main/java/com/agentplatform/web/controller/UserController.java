package com.agentplatform.web.controller;

import com.agentplatform.common.Result;
import com.agentplatform.persistence.entity.GroupEntity;
import com.agentplatform.persistence.entity.UserEntity;
import com.agentplatform.persistence.mapper.GroupMapper;
import com.agentplatform.persistence.mapper.UserMapper;
import com.agentplatform.runtime.user.UserAuthService;
import com.agentplatform.web.CurrentUser;
import com.agentplatform.web.dto.GroupOptionView;
import com.agentplatform.web.dto.LoginRequest;
import com.agentplatform.web.dto.LoginView;
import com.agentplatform.web.dto.UserOptionView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 身份与用户/小组的只读接口。
 *
 * <p>三个入口各有各的用途：{@code POST /api/auth/login} 是登录页唯一的写接口（姓名即身份，
 * 没注册过就自动注册）；{@code GET /api/auth/me} 让前端确认「我现在是谁」；
 * {@code GET /api/users} 和 {@code GET /api/groups} 分别服务登录页的「已有账号」快捷填入
 * 和技能授权的小组勾选。
 *
 * <p>接口返回的分组关系就是服务端判权用的同一份数据（{@code ai_group_member}），
 * 所以「登录页显示我属于商户运营组」和「我能看到该组被授权的技能」一定是一致的。
 */
@RestController
@RequestMapping("/api")
public class UserController {

    private final UserMapper userMapper;
    private final GroupMapper groupMapper;
    private final UserAuthService userAuthService;

    public UserController(
            UserMapper userMapper, GroupMapper groupMapper, UserAuthService userAuthService) {
        this.userMapper = userMapper;
        this.groupMapper = groupMapper;
        this.userAuthService = userAuthService;
    }

    /**
     * POST /api/auth/login —— 姓名换身份，唯一不需要 {@code X-User-Id} 的接口。
     *
     * <p>已注册直接进，未注册当场建号；返回体里的 {@code newAccount} 让前端能提示
     * 「已为你创建新账号」， {@code groupNames} 让用户一进来就知道自己能看到哪些范围的技能。
     */
    @PostMapping("/auth/login")
    public Result<LoginView> login(@RequestBody(required = false) LoginRequest request) {
        return Result.ok(
                userAuthService.loginByName(request == null ? null : request.name()));
    }

    /**
     * GET /api/auth/me —— 服务端解析出的当前身份。
     *
     * <p>前端刷新页面后靠它校验本地存的 userId 还有效（账号被停用时会返回 USER_NOT_FOUND），
     * 也方便 curl 排查判权问题时先看身份再看数据。
     */
    @GetMapping("/auth/me")
    public Result<UserOptionView> me(CurrentUser user) {
        UserEntity entity = userMapper.findEnabledById(user.userId());
        return Result.ok(
                new UserOptionView(
                        user.userId(),
                        entity != null && entity.getDisplayName() != null
                                ? entity.getDisplayName()
                                : user.displayName(),
                        entity == null ? null : entity.getDept(),
                        userAuthService.groupNamesOf(user.userId())));
    }

    /**
     * GET /api/users —— 启用中的用户列表。
     *
     * <p>小组数是个位数级别，这里按「先建 成员→小组名 索引」一次性查完，
     * 不做 per-user 查询；将来小组上百了应该换成一条 join 查询。
     */
    @GetMapping("/users")
    public Result<List<UserOptionView>> listUsers() {
        List<GroupEntity> groups = groupMapper.listAll();
        Map<String, List<String>> userGroups = new HashMap<>();
        if (groups != null) {
            for (GroupEntity group : groups) {
                List<String> members = groupMapper.listUserIdsByGroup(group.getGroupId());
                if (members == null) {
                    continue;
                }
                for (String member : members) {
                    userGroups.computeIfAbsent(member, k -> new ArrayList<>()).add(group.getName());
                }
            }
        }
        List<UserOptionView> views = new ArrayList<>();
        List<UserEntity> users = userMapper.listEnabled();
        if (users != null) {
            for (UserEntity user : users) {
                views.add(
                        new UserOptionView(
                                user.getUserId(),
                                user.getDisplayName(),
                                user.getDept(),
                                userGroups.getOrDefault(user.getUserId(), List.of())));
            }
        }
        return Result.ok(views);
    }

    /** GET /api/groups —— 小组列表（含成员数） */
    @GetMapping("/groups")
    public Result<List<GroupOptionView>> listGroups() {
        List<GroupEntity> groups = groupMapper.listAll();
        Map<String, GroupEntity> ordered = new LinkedHashMap<>();
        if (groups != null) {
            for (GroupEntity group : groups) {
                ordered.put(group.getGroupId(), group);
            }
        }
        List<GroupOptionView> views = new ArrayList<>();
        for (GroupEntity group : ordered.values()) {
            List<String> members = groupMapper.listUserIdsByGroup(group.getGroupId());
            views.add(
                    new GroupOptionView(
                            group.getGroupId(),
                            group.getName(),
                            members == null ? 0 : members.size()));
        }
        return Result.ok(views);
    }
}
