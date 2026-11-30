package com.agentplatform.web;

import com.agentplatform.common.BizErrorCode;
import com.agentplatform.common.BizException;
import com.agentplatform.persistence.entity.UserEntity;
import com.agentplatform.persistence.mapper.UserMapper;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * 把 {@code X-User-Id} 解析成 {@link CurrentUser}，顺带完成「用户必须存在且未停用」的校验。
 *
 * <p>放在参数解析器而不是拦截器里，是因为只有需要身份的接口才该付这次查询的代价，
 * 而且 Controller 方法签名直接写 {@code CurrentUser user} 比到处 {@code request.getHeader(...)} 可读性高得多。
 * 登录接口 {@code POST /api/auth/login} 的方法签名不写 {@code CurrentUser}，所以它是唯一不走这里的入口。
 */
public class CurrentUserArgumentResolver implements HandlerMethodArgumentResolver {

    public static final String HEADER = "X-User-Id";

    private final UserMapper userMapper;

    public CurrentUserArgumentResolver(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return CurrentUser.class.equals(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(
            MethodParameter parameter,
            ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest,
            WebDataBinderFactory binderFactory) {
        String userId = webRequest.getHeader(HEADER);
        if (userId == null || userId.isBlank()) {
            throw new BizException(BizErrorCode.USER_NOT_SPECIFIED);
        }
        UserEntity user = userMapper.findEnabledById(userId.trim());
        if (user == null) {
            throw new BizException(
                    BizErrorCode.USER_NOT_FOUND, "用户 " + userId + " 不存在或已停用");
        }
        return new CurrentUser(user.getUserId(), user.getDisplayName());
    }
}
