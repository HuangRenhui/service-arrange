package com.hrh.servicearrange.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 跨域配置。
 * <p>
 * 前端控制台是纯静态页面（默认 5173 端口），与后端 8082 不同源，必须放开 CORS 才能在浏览器里直接联调。
 * 默认只放开本机前端控制台（5173），生产通过 {@code security.cors-origins} 配置前端实际域名；
 * 配置为空则不开放跨域。
 */
@Configuration
public class WebCorsConfig implements WebMvcConfigurer {

    /**
     * 允许的来源，逗号分隔；默认只放开本机前端控制台，生产按需配置具体域名。
     */
    @Value("${security.cors-origins:http://127.0.0.1:5173,http://localhost:5173}")
    private String corsOrigins;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] origins = corsOrigins == null ? new String[0] : corsOrigins.split(",");
        java.util.List<String> allowed = new java.util.ArrayList<>(origins.length);
        for (String origin : origins) {
            if (origin != null && !origin.trim().isEmpty()) {
                allowed.add(origin.trim());
            }
        }
        if (allowed.isEmpty()) {
            //来源为空表示不开放跨域，不注册映射（避免 allowedOrigins 收到空数组直接报错）
            return;
        }
        registry.addMapping("/**")
                .allowedOrigins(allowed.toArray(new String[0]))
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("X-Trace-Id", "content-disposition", "X-Total-Count")
                .allowCredentials(false)
                .maxAge(3600);
    }
}
