package com.hrh.servicearrange.executor.impl;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hrh.servicearrange.dao.InstLogDao;
import com.hrh.servicearrange.dao.TaskDao;
import com.hrh.servicearrange.entity.Inst;
import com.hrh.servicearrange.entity.InstLog;
import com.hrh.servicearrange.entity.Task;
import com.hrh.servicearrange.executor.ErrorClass;
import com.hrh.servicearrange.executor.ErrorClassifier;
import com.hrh.servicearrange.executor.Execute;
import com.hrh.servicearrange.parser.annotation.CellType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.Properties;

@Service(CellType.OPERATOR_SQL)
public class SqlOperateExecutor implements Execute {

    /**
     * 错误码分类器：把 SQLState 映射为 SUCCESS / RETRYABLE / FATAL，
     * 用于区分死锁（可重试）与语法错误（重试无意义）
     */
    /**
     * 只读模式下的写操作关键字：用于识别「以 WITH 开头但实际是 DML CTE」的语句
     */
    private static final java.util.regex.Pattern WRITE_KEYWORD =
            java.util.regex.Pattern.compile("\\b(insert|update|delete|merge)\\b");

    @Autowired
    private ErrorClassifier errorClassifier;

    /**
     * 连接池管理器：优先使用命名数据源或按 jdbcUrl 复用的池，缺失时回退 DriverManager。
     */
    @Autowired(required = false)
    private com.hrh.servicearrange.utils.SqlDataSourceManager sqlDataSourceManager;

    /**
     * SQL 安全策略：只读模式、单语句、注释拦截。
     */
    @Autowired(required = false)
    private com.hrh.servicearrange.config.SqlProperties sqlProperties;

    @Override
    public Task runProcess(Task task, Inst inst, TaskDao taskDao, InstLogDao instLogDao) {
        Connection conn = null;
        Statement stmt = null;
        try {
            JSONObject inputs = JSONUtil.parseObj(task.getInputs());
            String jdbcUrl = inputs.getStr("jdbcUrl", inputs.getStr("url"));
            String sql = inputs.getStr("sql", inputs.getStr("script"));
            if (StringUtils.isEmpty(jdbcUrl) || StringUtils.isEmpty(sql)) {
                //配置缺失属于不可恢复的错误，直接判 FATAL，避免无意义重试
                task.setErrorClass(ErrorClass.FATAL.name());
                task.setErrorCode("CONFIG_MISSING");
                task.setErrorMessage("SQL 节点需要 jdbcUrl 与 sql");
                task.setState(Task.STATE_FAIL);
                instLogDao.save(new InstLog(task.getInstId(), task.getPlanId(), task.getNodeId(), task.getId(), InstLog.LEVEL_ERRO, "SQL 节点需要 jdbcUrl 与 sql"));
                return task;
            }
            String denyReason = checkSql(sql);
            if (denyReason != null) {
                task.setErrorClass(ErrorClass.FATAL.name());
                task.setErrorCode("SQL_REJECTED");
                task.setErrorMessage("SQL 被安全策略拒绝：" + denyReason);
                task.setState(Task.STATE_FAIL);
                instLogDao.save(new InstLog(task.getInstId(), task.getPlanId(), task.getNodeId(), task.getId(),
                        InstLog.LEVEL_ERRO, "SQL 被安全策略拒绝：" + denyReason));
                return task;
            }
            if (sqlDataSourceManager != null) {
                conn = sqlDataSourceManager.getConnection(inputs);
                //连接层只读兜底：只读数据源即使 SQL 校验被绕过，数据库也会拒绝写操作
                try {
                    conn.setReadOnly(sqlDataSourceManager.isReadOnly(inputs));
                } catch (Exception ignore) {
                    //部分驱动不支持会话级只读，忽略即可，安全仍由 checkSql 兜底
                }
            } else {
                tryLoadDriver(jdbcUrl);
                Properties props = new Properties();
                if (!StringUtils.isEmpty(inputs.getStr("username"))) {
                    props.setProperty("user", inputs.getStr("username"));
                }
                if (!StringUtils.isEmpty(inputs.getStr("password"))) {
                    props.setProperty("password", inputs.getStr("password"));
                }
                DriverManager.setLoginTimeout(loginTimeoutSeconds());
                conn = DriverManager.getConnection(jdbcUrl, props);
            }
            int maxRows = maxRows();
            stmt = conn.createStatement();
            stmt.setQueryTimeout(queryTimeoutSeconds());
            stmt.setMaxRows(maxRows);
            boolean hasResult = stmt.execute(sql);
            JSONObject out = JSONUtil.createObj();
            if (hasResult) {
                ResultSet rs = stmt.getResultSet();
                JSONArray rows = JSONUtil.createArray();
                ResultSetMetaData meta = rs.getMetaData();
                int cols = meta.getColumnCount();
                int count = 0;
                while (rs.next() && count < maxRows) {
                    JSONObject row = JSONUtil.createObj();
                    for (int i = 1; i <= cols; i++) {
                        row.set(meta.getColumnLabel(i), rs.getObject(i));
                    }
                    rows.add(row);
                    count++;
                }
                out.set("rows", rows);
                //显式告知调用方结果被截断，避免把不完整数据集当全量
                if (count >= maxRows) {
                    out.set("truncated", true).set("maxRows", maxRows);
                }
            } else {
                out.set("updateCount", stmt.getUpdateCount());
            }
            task.getOutputs().setContentType("application/json");
            task.getOutputs().setValue(JSONUtil.toJsonStr(out));
            task.setErrorClass(ErrorClass.SUCCESS.name());
            task.setErrorMessage(null);
            task.setState(Task.STATE_SUCCESS);
        } catch (Exception e) {
            //按 task.error-mapping.sql 的 sqlstate 分类：40001/40P01 等可重试，42xxx/07xxx 等不可重试
            ErrorClassifier.Verdict verdict = errorClassifier.classify(task, "sql", e);
            task.setErrorClass(verdict.getErrorClass().name());
            task.setErrorCode(verdict.getCode());
            task.setErrorMessage(verdict.getMessage());
            task.setState(Task.STATE_FAIL);
            instLogDao.save(new InstLog(task.getInstId(), task.getPlanId(), task.getNodeId(), task.getId(), InstLog.LEVEL_ERRO,
                    "SQL 执行失败（" + verdict.getErrorClass() + "）：" + e.getMessage()));
        } finally {
            try { if (stmt != null) stmt.close(); } catch (Exception ignored) {}
            try { if (conn != null) conn.close(); } catch (Exception ignored) {}
        }
        return task;
    }

    /**
     * SQL 安全校验：单语句、无注释、只读模式仅放行查询类语句。
     * 返回 null 表示放行。
     */
    String checkSql(String sql) {
        if (sql == null) {
            return "SQL 为空";
        }
        String normalized = sql.trim();
        String lower = normalized.toLowerCase();
        if (normalized.isEmpty()) {
            return "SQL 为空";
        }
        //去除字符串字面量后再判断分号，允许 "select ';'" 这类合法写法
        String withoutLiteral = lower.replaceAll("'(?:[^']|'')*'", "''");
        if (withoutLiteral.contains(";")) {
            String tail = withoutLiteral.substring(withoutLiteral.lastIndexOf(';') + 1).trim();
            if (!tail.isEmpty()) {
                return "只允许执行单条 SQL 语句";
            }
        }
        //注释判断同样基于去字面量文本，避免 "select 'a--b'" 这类合法查询被误拒
        if (withoutLiteral.contains("--") || withoutLiteral.contains("/*")) {
            return "不允许 SQL 注释";
        }
        if (sqlProperties != null && sqlProperties.isReadOnly()) {
            String first = withoutLiteral.replaceAll("^\\s*(\\(|\\s)*", "");
            boolean readOnly = first.startsWith("select") || first.startsWith("with")
                    || first.startsWith("show") || first.startsWith("explain") || first.startsWith("desc");
            if (!readOnly) {
                return "只读模式下仅允许 select/with/show/explain/desc；如确需写入，请将 task.sql.read-only 设为 false 并改用专用账号";
            }
            //WITH 在支持 DML CTE 的数据库上可携带写操作，仅看首词会漏判，需二次拦截
            if (first.startsWith("with") && WRITE_KEYWORD.matcher(withoutLiteral).find()) {
                return "只读模式下不允许 WITH 子句携带写操作";
            }
        }
        return null;
    }

    private int maxRows() {
        int value = sqlProperties == null ? 0 : sqlProperties.getMaxRows();
        return value > 0 ? value : 500;
    }

    private int queryTimeoutSeconds() {
        int value = sqlProperties == null ? 0 : sqlProperties.getQueryTimeoutSeconds();
        return value > 0 ? value : 15;
    }

    private int loginTimeoutSeconds() {
        int value = sqlProperties == null ? 0 : sqlProperties.getLoginTimeoutSeconds();
        return value > 0 ? value : 5;
    }

    private void tryLoadDriver(String jdbcUrl) {
        try {
            if (jdbcUrl.startsWith("jdbc:mysql")) {
                Class.forName("com.mysql.cj.jdbc.Driver");
            } else if (jdbcUrl.startsWith("jdbc:postgresql")) {
                Class.forName("org.postgresql.Driver");
            } else if (jdbcUrl.startsWith("jdbc:oracle")) {
                Class.forName("oracle.jdbc.OracleDriver");
            }
        } catch (ClassNotFoundException ignored) {
        }
    }
}
