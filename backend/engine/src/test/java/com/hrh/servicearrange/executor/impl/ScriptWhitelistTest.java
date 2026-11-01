package com.hrh.servicearrange.executor.impl;

import com.hrh.servicearrange.config.ScriptProperties;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 白盒测试：脚本算子安全策略。
 */
public class ScriptWhitelistTest {

    private ScriptProperties properties() {
        ScriptProperties properties = new ScriptProperties();
        properties.setEnabled(true);
        properties.setAllowedCommands(Arrays.asList("sh", "bash", "cmd", "python"));
        properties.setDeniedKeywords(Arrays.asList("rm -rf", "mkfs", "shutdown"));
        return properties;
    }

    @Test
    public void shouldAllowWhitelistedCommand() {
        List<String> cmd = Arrays.asList("sh", "-c", "echo hello");
        Assert.assertNull(ScriptOperateExecutor.validate(cmd, properties()));
    }

    @Test
    public void shouldRejectUnknownCommand() {
        List<String> cmd = Arrays.asList("curl", "http://evil");
        Assert.assertNotNull(ScriptOperateExecutor.validate(cmd, properties()));
    }

    @Test
    public void shouldRejectDeniedKeyword() {
        List<String> cmd = Arrays.asList("sh", "-c", "rm -rf /");
        Assert.assertNotNull(ScriptOperateExecutor.validate(cmd, properties()));
    }

    @Test
    public void shouldRejectWhenDisabled() {
        ScriptProperties properties = properties();
        properties.setEnabled(false);
        Assert.assertNotNull(ScriptOperateExecutor.validate(Collections.singletonList("sh"), properties));
    }

    @Test
    public void shouldAllowPythonInlineScript() {
        List<String> cmd = Arrays.asList("python", "-c", "print(1+1)");
        Assert.assertNull(ScriptOperateExecutor.validate(cmd, properties()));
    }
}
