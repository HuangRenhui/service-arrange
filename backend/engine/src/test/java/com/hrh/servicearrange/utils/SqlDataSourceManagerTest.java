package com.hrh.servicearrange.utils;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hrh.servicearrange.config.SqlProperties;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;

/**
 * SQL 数据源管理：命名数据源解析、内联 url 校验、池水位可观测。
 * 不连接数据库（Hikari 采用懒初始化）。
 */
public class SqlDataSourceManagerTest {

    private SqlDataSourceManager manager;
    private SqlProperties properties;

    @Before
    public void setUp() throws Exception {
        manager = new SqlDataSourceManager();
        properties = new SqlProperties();
        SqlProperties.DataSourceDef def = new SqlProperties.DataSourceDef();
        def.setJdbcUrl("jdbc:mysql://127.0.0.1:3306/demo");
        def.setUsername("root");
        def.setMaxPoolSize(5);
        def.setReadOnly(true);
        properties.getDatasources().put("demo", def);
        properties.getDefaultPool().setConnectionTimeoutMs(300L);
        Field field = SqlDataSourceManager.class.getDeclaredField("properties");
        field.setAccessible(true);
        field.set(manager, properties);
    }

    @Test
    public void shouldRejectWhenNoDatasourceAndNoUrl() throws Exception {
        JSONObject inputs = JSONUtil.createObj().set("sql", "select 1");
        try {
            manager.getConnection(inputs);
            Assert.fail("缺少数据源时应抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("datasource"));
        }
    }

    @Test
    public void shouldRejectUnknownDatasourceName() throws Exception {
        JSONObject inputs = JSONUtil.createObj().set("datasource", "not-exists");
        try {
            manager.getConnection(inputs);
            Assert.fail("未知数据源应抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("not-exists"));
        }
    }

    @Test
    public void shouldReadReadOnlyFlagFromNamedDatasource() {
        Assert.assertTrue(manager.isReadOnly(JSONUtil.createObj().set("datasource", "demo")));
        //内联数据源沿用全局只读策略
        Assert.assertTrue(manager.isReadOnly(JSONUtil.createObj().set("jdbcUrl", "jdbc:mysql://x:3306/y")));
    }

    @Test
    public void statsShouldBeEmptyBeforeFirstUse() {
        Assert.assertTrue(manager.stats().isEmpty());
    }

}
