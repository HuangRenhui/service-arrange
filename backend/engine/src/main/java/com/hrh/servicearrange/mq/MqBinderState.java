package com.hrh.servicearrange.mq;

/**
 * 本进程是否装配了 MQ 消费端（binder）。
 * <p>
 * {@code auto} 模式在启动时同步探活一次：可达才装配 binder；不可达则整个进程固定走本地直连，
 * 避免 Spring Cloud Stream 在 MQ 不可达时后台无限重连刷日志、占用连接线程。
 * 未装配 binder 时不允许运行时切回 MQ（没有消费端，投到 MQ 的消息会无人消费），
 * MQ 恢复后需重启进程才会启用 MQ。
 */
public final class MqBinderState {

    private static volatile boolean enabled;

    private MqBinderState() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    static void setEnabled(boolean value) {
        enabled = value;
    }
}
