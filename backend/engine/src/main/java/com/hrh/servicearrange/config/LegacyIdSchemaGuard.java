package com.hrh.servicearrange.config;

import com.hrh.servicearrange.entity.Inst;
import com.hrh.servicearrange.entity.InstLog;
import com.hrh.servicearrange.entity.Plan;
import com.hrh.servicearrange.entity.PlanSchedule;
import com.hrh.servicearrange.entity.PlanVersion;
import com.hrh.servicearrange.entity.Task;
import com.mongodb.client.MongoCollection;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

import com.mongodb.client.model.Filters;

import java.util.Arrays;
import java.util.List;

/**
 * 旧版主键结构检查。
 * <p>
 * 旧版 Spring Data MongoDB 允许 {@code @Id @Field("id")} 把主键写到文档的 {@code id} 字段，
 * 而 3.x 起强制映射到 {@code _id}。如果不做迁移直接升级，ID 查询会全部落空、保存还会写出重复文档。
 * 这里在启动时检测「存在 id 字段但 _id 不是字符串」的旧数据：命中即拒绝启动并提示执行迁移脚本；
 * Mongo 暂时不可达时只告警，交给 /health 暴露 DOWN，避免把可用性问题伪装成数据问题。
 */
@Slf4j
@Component
public class LegacyIdSchemaGuard implements ApplicationRunner, Ordered {

    private static final List<String> COLLECTIONS = Arrays.asList(
            Inst.TABLE_NAME, Task.TABLE_NAME, Plan.TABLE_NAME, PlanVersion.TABLE_NAME,
            PlanSchedule.TABLE_NAME, InstLog.TABLE_NAME, "REGISTER_INFO");

    @Value("${task.mongo.legacy-id-check-enabled:true}")
    private boolean enabled;

    private final MongoTemplate mongoTemplate;

    public LegacyIdSchemaGuard(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.warn("已通过 task.mongo.legacy-id-check-enabled=false 跳过旧主键结构检查");
            return;
        }
        //先 ping 一次：Mongo 不可达时只付出一次（默认 3s）超时，而不是每个集合都等一遍
        try {
            mongoTemplate.getDb().runCommand(new Document("ping", 1));
        } catch (Exception e) {
            log.warn("旧主键结构检查跳过（Mongo 暂不可用）：{}", e.getMessage());
            return;
        }
        Bson legacyFilter = Filters.and(Filters.exists("id"), Filters.not(Filters.type("_id", "string")));
        long total = 0;
        StringBuilder hit = new StringBuilder();
        for (String collection : COLLECTIONS) {
            try {
                MongoCollection<Document> coll = mongoTemplate.getCollection(collection);
                long count = coll.countDocuments(legacyFilter);
                if (count > 0) {
                    total += count;
                    hit.append(collection).append('=').append(count).append(' ');
                }
            } catch (Exception e) {
                //Mongo 不可达时不做数据判断：保留原有「可启动、/health=DOWN」的行为
                log.warn("旧主键结构检查跳过（Mongo 暂不可用）：{}", e.getMessage());
                return;
            }
        }
        if (total > 0) {
            throw new IllegalStateException("检测到旧版主键结构（_id 为 ObjectId 且文档存在 id 字段）：" + hit
                    + "。请先停机执行 scripts/migrate-id-field.js 完成主键迁移再启动；"
                    + "否则升级后按 id 的查询会失效并产生重复数据。");
        }
    }
}
