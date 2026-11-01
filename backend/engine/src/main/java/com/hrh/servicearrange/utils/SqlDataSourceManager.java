package com.hrh.servicearrange.utils;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.SecureUtil;
import cn.hutool.json.JSONObject;
import com.hrh.servicearrange.config.SqlProperties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SQL 算子数据源管理。
 * <p>
 * 统一用 HikariCP：命名数据源来自 {@code task.sql.datasources}，节点内联 {@code jdbcUrl} 也会按
 * 「url+账号」哈希复用同一个池，避免每次调用都 DriverManager 建连。
 * 池初始化不阻塞启动（{@code initializationFailTimeout=-1}），数据库不可达只影响该节点执行。
 */
@Slf4j
@Component
public class SqlDataSourceManager {

    /**
     * 单池最大连接数上限：节点入参可调小，但不能通过 DSL 把数据库连接数打满
     */
    private static final int MAX_POOL_SIZE_CAP = 50;

    private final Map<String, HikariDataSource> pools = new ConcurrentHashMap<>();

    /**
     * 池的最后访问时间，用于池数量超限时按 LRU 淘汰
     */
    private final Map<String, Long> lastAccess = new ConcurrentHashMap<>();

    private final Object poolLock = new Object();

    /**
     * 进程内最多保留的连接池数量：DSL 可传任意 jdbcUrl，无上限会把数据库连接与本地线程耗尽
     */
    @Value("${task.sql.max-pools:64}")
    private int maxPools;

    @Autowired
    private SqlProperties properties;

    /**
     * 按节点入参取连接：优先 {@code datasource} 名，其次 {@code jdbcUrl}，都没有则报错。
     */
    public Connection getConnection(JSONObject inputs) throws SQLException {
        String name = first(inputs, "datasource", "dsName", "dataSource");
        if (StrUtil.isNotEmpty(name)) {
            return pool(name, null).getConnection();
        }
        String url = first(inputs, "jdbcUrl", "url");
        if (StrUtil.isEmpty(url)) {
            throw new IllegalArgumentException("SQL 节点需要 datasource 或 jdbcUrl");
        }
        return pool(null, inputs).getConnection();
    }

    /**
     * 该数据源是否按只读打开连接。
     */
    public boolean isReadOnly(JSONObject inputs) {
        String name = first(inputs, "datasource", "dsName", "dataSource");
        if (StrUtil.isNotEmpty(name)) {
            SqlProperties.DataSourceDef def = properties.getDatasources().get(name);
            return def != null && effectiveReadOnly(def);
        }
        return effectiveReadOnly(inlineDef(inputs));
    }

    /**
     * 连接层只读判定：全局 {@code task.sql.read-only} 是总开关，单个数据源只能在其基础上更严。
     */
    private boolean effectiveReadOnly(SqlProperties.DataSourceDef def) {
        return properties.isReadOnly() || (def != null && def.isReadOnly());
    }

    /**
     * 池水位，供 /health 与 /metrics 观测。
     */
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        pools.forEach((name, ds) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            try {
                item.put("active", ds.getHikariPoolMXBean() == null ? -1 : ds.getHikariPoolMXBean().getActiveConnections());
                item.put("idle", ds.getHikariPoolMXBean() == null ? -1 : ds.getHikariPoolMXBean().getIdleConnections());
                item.put("total", ds.getHikariPoolMXBean() == null ? -1 : ds.getHikariPoolMXBean().getTotalConnections());
                item.put("max", ds.getMaximumPoolSize());
            } catch (Exception e) {
                item.put("error", e.getMessage());
            }
            result.put(name, item);
        });
        return result;
    }

    private HikariDataSource pool(String name, JSONObject inlineInputs) {
        if (StrUtil.isNotEmpty(name)) {
            SqlProperties.DataSourceDef def = properties.getDatasources().get(name);
            if (def == null || !def.hasUrl()) {
                throw new IllegalArgumentException("数据源未配置或缺少 jdbcUrl：" + name);
            }
            return poolFor("ds:" + name, "ds-" + name, def);
        }
        SqlProperties.DataSourceDef def = inlineDef(inlineInputs);
        //账号与密码参与哈希：凭据轮换后必须新建池，否则会一直复用旧凭据直到被 LRU 淘汰
        String cacheKey = "url:" + SecureUtil.md5(def.getJdbcUrl() + "|" + StrUtil.nullToEmpty(def.getUsername())
                + "|" + StrUtil.nullToEmpty(def.getPassword()));
        return poolFor(cacheKey, "inline-" + cacheKey.substring(4, 12), def);
    }

    /**
     * 取池（不存在则创建）：创建前按 LRU 淘汰，保证进程内池数量不超过 {@code task.sql.max-pools}。
     */
    private HikariDataSource poolFor(String cacheKey, String poolName, SqlProperties.DataSourceDef def) {
        HikariDataSource existing = pools.get(cacheKey);
        if (existing != null) {
            lastAccess.put(cacheKey, System.currentTimeMillis());
            return existing;
        }
        synchronized (poolLock) {
            existing = pools.get(cacheKey);
            if (existing != null) {
                lastAccess.put(cacheKey, System.currentTimeMillis());
                return existing;
            }
            HikariDataSource created = build(poolName, def);
            evictIfNeeded();
            pools.put(cacheKey, created);
            lastAccess.put(cacheKey, System.currentTimeMillis());
            return created;
        }
    }

    /**
     * 池数量达到上限时淘汰最久未使用的池（LRU）。
     */
    private void evictIfNeeded() {
        int limit = maxPools > 0 ? maxPools : 64;
        while (pools.size() >= limit) {
            String oldestKey = null;
            long oldestTime = Long.MAX_VALUE;
            for (Map.Entry<String, Long> entry : lastAccess.entrySet()) {
                long time = entry.getValue() == null ? 0L : entry.getValue();
                if (time < oldestTime) {
                    oldestTime = time;
                    oldestKey = entry.getKey();
                }
            }
            if (oldestKey == null) {
                return;
            }
            HikariDataSource removed = pools.remove(oldestKey);
            lastAccess.remove(oldestKey);
            if (removed != null) {
                log.info("SQL 连接池数量达到上限 {}，淘汰最久未使用的池 {}", limit, removed.getPoolName());
                try {
                    removed.close();
                } catch (Exception e) {
                    log.warn("淘汰 SQL 连接池失败：{}", e.getMessage());
                }
            }
        }
    }

    private SqlProperties.DataSourceDef inlineDef(JSONObject inputs) {
        SqlProperties.DataSourceDef def = new SqlProperties.DataSourceDef();
        SqlProperties.DataSourceDef defaults = properties.getDefaultPool();
        if (defaults != null) {
            def.setMaxPoolSize(defaults.getMaxPoolSize());
            def.setMinIdle(defaults.getMinIdle());
            def.setConnectionTimeoutMs(defaults.getConnectionTimeoutMs());
            def.setIdleTimeoutMs(defaults.getIdleTimeoutMs());
            def.setMaxLifetimeMs(defaults.getMaxLifetimeMs());
        }
        def.setJdbcUrl(first(inputs, "jdbcUrl", "url"));
        def.setUsername(first(inputs, "username", "user"));
        def.setPassword(first(inputs, "password", "pwd"));
        def.setDriverClassName(inputs.getStr("driverClassName"));
        Integer maxPool = inputs.getInt("maxPoolSize");
        if (maxPool != null && maxPool > 0) {
            def.setMaxPoolSize(maxPool);
        }
        def.setReadOnly(properties.isReadOnly());
        return def;
    }

    private HikariDataSource build(String poolName, SqlProperties.DataSourceDef def) {
        String jdbcUrl = def.getJdbcUrl();
        if (StrUtil.isEmpty(jdbcUrl) || !jdbcUrl.trim().toLowerCase().startsWith("jdbc:")) {
            throw new IllegalArgumentException("jdbcUrl 必须以 jdbc: 开头：" + jdbcUrl);
        }
        int maxPoolSize = Math.min(MAX_POOL_SIZE_CAP, Math.max(1, def.getMaxPoolSize()));
        HikariConfig config = new HikariConfig();
        config.setPoolName("sa-sql-" + poolName);
        config.setJdbcUrl(jdbcUrl.trim());
        if (StrUtil.isNotEmpty(def.getUsername())) {
            config.setUsername(def.getUsername());
        }
        if (def.getPassword() != null) {
            config.setPassword(def.getPassword());
        }
        if (StrUtil.isNotEmpty(def.getDriverClassName())) {
            config.setDriverClassName(def.getDriverClassName());
        }
        config.setMaximumPoolSize(maxPoolSize);
        config.setMinimumIdle(Math.max(0, Math.min(def.getMinIdle(), maxPoolSize)));
        config.setConnectionTimeout(Math.max(250L, def.getConnectionTimeoutMs()));
        config.setIdleTimeout(Math.max(10000L, def.getIdleTimeoutMs()));
        config.setMaxLifetime(Math.max(30000L, def.getMaxLifetimeMs()));
        config.setReadOnly(effectiveReadOnly(def));
        //数据库不可达时不要阻塞应用启动，首个请求失败即可
        config.setInitializationFailTimeout(-1);
        log.info("初始化 SQL 连接池 pool={} url={}", config.getPoolName(), def.getJdbcUrl());
        return new HikariDataSource(config);
    }

    @PreDestroy
    public void close() {
        pools.values().forEach(ds -> {
            try {
                ds.close();
            } catch (Exception e) {
                log.warn("关闭 SQL 连接池失败：{}", e.getMessage());
            }
        });
        pools.clear();
        lastAccess.clear();
    }

    private static String first(JSONObject inputs, String... keys) {
        if (inputs == null) {
            return null;
        }
        for (String key : keys) {
            String value = inputs.getStr(key);
            if (StrUtil.isNotEmpty(value)) {
                return value;
            }
        }
        return null;
    }
}
