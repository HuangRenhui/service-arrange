package com.hrh.servicearrange.mq;

import cn.hutool.core.util.StrUtil;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * MQ 监听装配条件。
 * <p>
 * <ul>
 *     <li>{@code local}：不装配 {@code @EnableBinding}，从根上不创建 RabbitMQ / binder 连接；</li>
 *     <li>{@code mq}：严格依赖 MQ，始终装配；</li>
 *     <li>{@code auto}：启动时同步探活一次，可达才装配；不可达则本进程固定本地直连，
 *         避免 Spring Cloud Stream 后台无限重连。探活结果记录在 {@link MqBinderState}。</li>
 * </ul>
 * 这里直接读 Environment 而不依赖注解占位符解析，避免不同 Spring 版本下的解析差异。
 */
public class OnMqDispatchCondition implements Condition {

    private static final String MODE_KEY = "task.dispatch.mode";

    /**
     * binder 装配判断只做一次（run/result 两个监听器共用），避免启动时重复建连
     */
    private static volatile Boolean autoDecision;

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Environment environment = context.getEnvironment();
        String mode = environment == null ? "auto" : environment.getProperty(MODE_KEY, "auto");
        String normalized = mode == null ? "auto" : mode.trim().toLowerCase();
        if ("local".equals(normalized)) {
            MqBinderState.setEnabled(false);
            return false;
        }
        if ("mq".equals(normalized)) {
            MqBinderState.setEnabled(true);
            return true;
        }
        Boolean decision = autoDecision;
        if (decision == null) {
            synchronized (OnMqDispatchCondition.class) {
                decision = autoDecision;
                if (decision == null) {
                    decision = probe(environment);
                    autoDecision = decision;
                }
            }
        }
        MqBinderState.setEnabled(decision);
        return decision;
    }

    /**
     * auto 模式启动探活：地址优先级与 {@link MqAvailability} 一致。
     */
    private boolean probe(Environment environment) {
        if (environment == null) {
            return false;
        }
        int timeout = parseInt(environment.getProperty("task.dispatch.probe-timeout-ms"), 1000);
        String address = environment.getProperty("task.dispatch.address");
        if (StrUtil.isBlank(address)) {
            address = environment.getProperty(
                    "spring.cloud.stream.binders.rabbit_cluster.environment.spring.rabbitmq.addresses");
        }
        if (StrUtil.isBlank(address)) {
            String host = environment.getProperty("spring.rabbitmq.host", "localhost");
            String port = environment.getProperty("spring.rabbitmq.port", "5672");
            address = host + ":" + port;
        }
        String normalized = normalize(address);
        String host = normalized;
        int port = 5672;
        int index = normalized.lastIndexOf(':');
        if (index > 0) {
            host = normalized.substring(0, index);
            port = parseInt(normalized.substring(index + 1), 5672);
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), Math.max(200, timeout));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String normalize(String raw) {
        String address = raw == null ? "" : raw.trim();
        int schemeIndex = address.indexOf("://");
        if (schemeIndex >= 0) {
            address = address.substring(schemeIndex + 3);
        }
        int atIndex = address.lastIndexOf('@');
        if (atIndex >= 0) {
            address = address.substring(atIndex + 1);
        }
        int slashIndex = address.indexOf('/');
        if (slashIndex >= 0) {
            address = address.substring(0, slashIndex);
        }
        return address.split(",")[0].trim();
    }

    private int parseInt(String value, int defaultValue) {
        try {
            return Integer.parseInt(value == null ? "" : value.trim());
        } catch (Exception e) {
            return defaultValue;
        }
    }
}
