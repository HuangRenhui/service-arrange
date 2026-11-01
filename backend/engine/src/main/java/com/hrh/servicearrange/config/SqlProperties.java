package com.hrh.servicearrange.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SQL 算子安全、资源限制与数据源配置。
 * <p>
 * 数据源按名字配置在 {@code task.sql.datasources.<name>} 下，节点通过 {@code datasource} 字段引用；
 * 未配置数据源时也支持节点内直接写 {@code jdbcUrl}，运行时会按 url 复用同一个连接池。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "task.sql")
public class SqlProperties {

    /**
     * 是否只允许只读语句（select / with / show / explain / desc）。
     */
    private boolean readOnly = true;

    /**
     * 单次查询最多返回行数，防止大表把内存打爆。
     */
    private int maxRows = 500;

    /**
     * 语句执行超时（秒）。
     */
    private int queryTimeoutSeconds = 15;

    /**
     * 连接登录超时（秒），仅对未走连接池的内联连接生效。
     */
    private int loginTimeoutSeconds = 5;

    /**
     * 命名数据源：key 为数据源名，节点用 {@code datasource} 字段引用。
     */
    private Map<String, DataSourceDef> datasources = new LinkedHashMap<>();

    /**
     * 未命名数据源的默认池参数。
     */
    private DataSourceDef defaultPool = new DataSourceDef();

    @Getter
    @Setter
    public static class DataSourceDef {
        /**
         * JDBC 连接串，如 jdbc:mysql://127.0.0.1:3306/db?useSSL=false。
         */
        private String jdbcUrl;
        private String username;
        private String password;
        private String driverClassName;
        /**
         * 最大连接数。
         */
        private int maxPoolSize = 10;
        /**
         * 最小空闲连接数。
         */
        private int minIdle = 1;
        /**
         * 获取连接超时（毫秒）。
         */
        private long connectionTimeoutMs = 3000L;
        /**
         * 空闲回收时间（毫秒）。
         */
        private long idleTimeoutMs = 60000L;
        /**
         * 连接最大存活时间（毫秒）。
         */
        private long maxLifetimeMs = 1800000L;
        /**
         * 该数据源是否只读（只读模式下的默认值）。
         */
        private boolean readOnly;

        public boolean hasUrl() {
            return jdbcUrl != null && !jdbcUrl.trim().isEmpty();
        }
    }
}
