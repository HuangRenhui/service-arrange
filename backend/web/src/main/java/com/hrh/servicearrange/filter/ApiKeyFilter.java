package com.hrh.servicearrange.filter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 接口鉴权过滤器。
 * <p>
 * 通过固定 API Key 做最小可用鉴权，避免编排平台（可执行脚本、可发任意 HTTP）暴露在公网。
 * {@code security.api-key} 为空时关闭鉴权，保持本地调试开箱即用。
 * 仅支持 {@code X-API-Key} 头与 {@code Authorization: Bearer xxx}；不接受 URL 参数传 key，
 * 避免密钥被网关、代理、浏览器历史与访问日志记录。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiKeyFilter implements javax.servlet.Filter {

    @Value("${security.api-key:}")
    private String apiKey;

    @Value("${security.white-list:/health,/actuator,/error}")
    private String whiteList;

    /**
     * 是否强制要求配置 API Key：开启后 api-key 为空则直接拒绝启动，
     * 避免生产环境漏配环境变量导致编排平台接口在无鉴权状态下对外服务。
     */
    @Value("${security.require-api-key:false}")
    private boolean requireApiKey;

    @javax.annotation.PostConstruct
    public void checkApiKeyConfigured() {
        if (requireApiKey && !StringUtils.hasText(apiKey)) {
            throw new IllegalStateException(
                    "security.require-api-key=true 但 security.api-key 为空，拒绝启动：请配置 SA_API_KEY 或显式关闭该校验");
        }
    }

    @Override
    public void doFilter(javax.servlet.ServletRequest request, javax.servlet.ServletResponse response,
                         FilterChain chain) throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse resp = (HttpServletResponse) response;
        if (!StringUtils.hasText(apiKey) || "OPTIONS".equalsIgnoreCase(req.getMethod()) || isWhiteListed(req)) {
            chain.doFilter(request, response);
            return;
        }
        String token = req.getHeader("X-API-Key");
        if (!StringUtils.hasText(token)) {
            String authorization = req.getHeader("Authorization");
            if (StringUtils.hasText(authorization) && authorization.toLowerCase().startsWith("bearer ")) {
                token = authorization.substring(7).trim();
            }
        }
        //恒定时间比较，避免按字符逐位比较泄露密钥长度与前缀
        if (token != null && java.security.MessageDigest.isEqual(
                apiKey.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            chain.doFilter(request, response);
            return;
        }
        resp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        resp.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resp.setContentType("application/json;charset=UTF-8");
        resp.getWriter().write("{\"code\":401,\"msg\":\"未授权：缺少或错误的 API Key\",\"data\":null}");
    }

    private boolean isWhiteListed(HttpServletRequest req) {
        if (!StringUtils.hasText(whiteList)) {
            return false;
        }
        String path = req.getServletPath();
        for (String item : whiteList.split(",")) {
            String prefix = item.trim();
            if (!prefix.isEmpty() && path != null && path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
