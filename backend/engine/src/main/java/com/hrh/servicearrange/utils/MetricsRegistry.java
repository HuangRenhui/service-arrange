package com.hrh.servicearrange.utils;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 轻量指标登记表。
 * <p>
 * 不引入 micrometer / actuator，也能在 /health 与 /metrics 暴露关键计数：
 * 任务执行量、成功失败数、MQ 降级次数、死信数等。
 * 仅做进程内累加，重启清零，用于排障而非长期存储。
 */
@Component
public class MetricsRegistry {

    public static final String TASK_STARTED = "task.started";
    public static final String TASK_SUCCESS = "task.success";
    public static final String TASK_FAIL = "task.fail";
    public static final String TASK_TIMEOUT = "task.timeout";
    public static final String COMPENSATE_TRIGGERED = "compensate.triggered";
    public static final String MQ_SENT = "mq.sent";
    public static final String MQ_FALLBACK = "mq.fallback";
    public static final String DEAD_LETTER = "mq.deadLetter";
    public static final String INST_RESULT_DUPLICATE = "inst.resultDuplicate";

    private final ConcurrentHashMap<String, AtomicLong> counters = new ConcurrentHashMap<>();

    public void increment(String name) {
        counters.computeIfAbsent(name, k -> new AtomicLong()).incrementAndGet();
    }

    public void increment(String name, long delta) {
        counters.computeIfAbsent(name, k -> new AtomicLong()).addAndGet(delta);
    }

    public long get(String name) {
        AtomicLong value = counters.get(name);
        return value == null ? 0 : value.get();
    }

    public Map<String, Long> snapshot() {
        Map<String, Long> result = new LinkedHashMap<>();
        counters.forEach((k, v) -> result.put(k, v.get()));
        return result;
    }
}
