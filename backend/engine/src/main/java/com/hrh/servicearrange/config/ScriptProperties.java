package com.hrh.servicearrange.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 脚本算子安全策略。
 * <p>
 * 脚本算子的入参来自 DSL，等同于允许远程执行命令，必须做最小化收敛：
 * 关闭开关、限制可执行文件白名单、拦截高危关键字。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "task.script")
public class ScriptProperties {

    /**
     * 是否允许执行脚本算子。
     * <p>
     * 默认关闭：脚本节点等同于在宿主机上执行任意命令，必须由运维显式开启。
     * 本地联调在 {@code application-local.yml} 打开，生产通过环境变量控制。
     */
    private boolean enabled = false;

    /**
     * 允许的可执行文件白名单（命令首词），为空表示不限制。
     */
    private List<String> allowedCommands = new ArrayList<>(Arrays.asList(
            "sh", "bash", "cmd", "powershell", "java", "python", "python3"));

    /**
     * 命中即拒绝执行的关键字。默认给出破坏性命令基线，业务方可追加覆盖。
     */
    private List<String> deniedKeywords = new ArrayList<>(Arrays.asList(
            "rm -rf", "mkfs", "shutdown", "reboot", "dd if=", "chmod 777", ":(){"));
}
