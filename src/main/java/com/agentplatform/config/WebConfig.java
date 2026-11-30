package com.agentplatform.config;

import com.agentplatform.persistence.mapper.UserMapper;
import com.agentplatform.web.CurrentUserArgumentResolver;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web 层装配。
 *
 * <p>只做一件事：注册 {@link CurrentUserArgumentResolver}，让所有接口的方法签名里直接写
 * {@code CurrentUser user} 就能拿到已校验身份。
 *
 * <p>刻意不配跨域：前端 {@code static/index.html} 和 API 同源（都在 9000），
 * 打开 CORS 反而会给内部平台增加一个不必要的攻击面。真要前后端分离部署，再按域名白名单加。
 */
@Configuration(proxyBeanMethods = false)
public class WebConfig implements WebMvcConfigurer {

    private final UserMapper userMapper;

    public WebConfig(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new CurrentUserArgumentResolver(userMapper));
    }
}
