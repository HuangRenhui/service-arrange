package com.hrh.servicearrange.executor.impl;

import com.hrh.servicearrange.config.SqlProperties;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;

/**
 * SQL 算子安全策略：只读模式、单语句、注释注入。
 */
public class SqlOperateExecutorTest {

    private SqlOperateExecutor executor;

    @Before
    public void setUp() throws Exception {
        executor = new SqlOperateExecutor();
        SqlProperties properties = new SqlProperties();
        properties.setReadOnly(true);
        Field field = SqlOperateExecutor.class.getDeclaredField("sqlProperties");
        field.setAccessible(true);
        field.set(executor, properties);
    }

    @Test
    public void shouldAllowSelect() {
        Assert.assertNull(executor.checkSql("select * from t where id = ?"));
        Assert.assertNull(executor.checkSql("  WITH x AS (select 1) select * from x"));
    }

    @Test
    public void shouldRejectDmlInReadOnlyMode() {
        Assert.assertNotNull(executor.checkSql("update t set a = 1"));
        Assert.assertNotNull(executor.checkSql("delete from t"));
        Assert.assertNotNull(executor.checkSql("drop table t"));
    }

    @Test
    public void shouldRejectMultiStatementAndComment() {
        Assert.assertNotNull(executor.checkSql("select 1; delete from t"));
        Assert.assertNotNull(executor.checkSql("select * from t -- comment"));
        Assert.assertNotNull(executor.checkSql("select * from t /* x */"));
    }

    @Test
    public void shouldAllowSemicolonInsideLiteral() {
        Assert.assertNull(executor.checkSql("select * from t where a = ';'"));
    }
}
