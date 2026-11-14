package com.hrh.servicearrange.controller;

import com.hrh.servicearrange.config.TaskDispatchProperties;
import com.hrh.servicearrange.mq.MqAvailability;
import com.hrh.servicearrange.mq.TaskDispatcher;
import com.hrh.servicearrange.utils.MetricsRegistry;
import com.hrh.servicearrange.vo.ApiResponse;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class HealthController {

    private final MongoTemplate mongoTemplate;
    private final TaskDispatchProperties dispatchProperties;
    private final MqAvailability mqAvailability;
    private final TaskDispatcher taskDispatcher;
    private final MetricsRegistry metricsRegistry;

    public HealthController(MongoTemplate mongoTemplate,
                            TaskDispatchProperties dispatchProperties,
                            MqAvailability mqAvailability,
                            TaskDispatcher taskDispatcher,
                            MetricsRegistry metricsRegistry) {
        this.mongoTemplate = mongoTemplate;
        this.dispatchProperties = dispatchProperties;
        this.mqAvailability = mqAvailability;
        this.taskDispatcher = taskDispatcher;
        this.metricsRegistry = metricsRegistry;
    }

    /**
     * 存活 + 依赖探活。
     * <p>
     * MongoDB 不可用时返回 503 且 {@code status=DOWN}，否则容器编排的 healthcheck 会一直把失联实例当健康节点。
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        String mongo = probeMongo();
        boolean up = "UP".equals(mongo);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", up ? "UP" : "DOWN");
        data.put("mongo", mongo);
        data.put("dispatch", dispatchInfo());
        data.put("metrics", metricsRegistry.snapshot());
        return ResponseEntity.status(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse.ok(data));
    }

    /**
     * 计数快照，便于人工排查或由侧车二次采集。
     */
    @GetMapping("/metrics")
    public Map<String, Object> metrics() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("counters", metricsRegistry.snapshot());
        return ApiResponse.ok(data);
    }

    /**
     * Prometheus 抓取端点：纯文本格式，可直接配 scrape_configs。
     */
    @GetMapping(value = "/metrics/prometheus", produces = "text/plain;charset=UTF-8")
    public ResponseEntity<String> prometheus() {
        StringBuilder sb = new StringBuilder();
        sb.append("# HELP sa_counter 编排平台进程内计数\n");
        sb.append("# TYPE sa_counter counter\n");
        metricsRegistry.snapshot().forEach((key, value) -> {
            String name = "sa_" + key.replace('.', '_').replace('-', '_');
            sb.append(name).append(' ').append(value).append('\n');
        });
        sb.append("# HELP sa_mongo_up MongoDB 探活结果，1=UP\n");
        sb.append("# TYPE sa_mongo_up gauge\n");
        sb.append("sa_mongo_up ").append("UP".equals(probeMongo()) ? 1 : 0).append('\n');
        sb.append("# HELP sa_mq_available MQ 可达性，1=可达\n");
        sb.append("# TYPE sa_mq_available gauge\n");
        sb.append("sa_mq_available ").append(mqAvailability.isAvailable() ? 1 : 0).append('\n');
        return ResponseEntity.ok()
                .header("Content-Type", "text/plain;charset=UTF-8")
                .body(sb.toString());
    }

    /**
     * 任务投递状态：配置模式 + 实际通道 + MQ 可达性，便于确认是否已降级为本地直连
     */
    private Map<String, Object> dispatchInfo() {
        Map<String, Object> dispatch = new LinkedHashMap<>();
        dispatch.put("mode", dispatchProperties.normalizedMode());
        dispatch.put("channel", taskDispatcher.currentChannel());
        if (dispatchProperties.needProbe()) {
            dispatch.put("mqAvailable", mqAvailability.isAvailable());
            dispatch.put("mqLastError", mqAvailability.getLastError());
        }
        return dispatch;
    }

    private String probeMongo() {
        try {
            mongoTemplate.getDb().runCommand(new org.bson.Document("ping", 1));
            return "UP";
        } catch (Exception e) {
            return "DOWN";
        }
    }
}
