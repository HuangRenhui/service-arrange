package com.hrh.servicearrange.config;

import cn.hutool.core.util.StrUtil;
import com.hrh.servicearrange.entity.Inst;
import com.hrh.servicearrange.entity.PlanSchedule;
import com.hrh.servicearrange.entity.PlanVersion;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * 启动时尽力创建业务索引。
 * <p>
 * 用代码显式创建而不是注解：部分兼容实现不支持 createIndexes，注解方式会让整个上下文启动失败；
 * 这里失败只告警，不影响主链路。
 */
@Slf4j
@Component
public class MongoIndexInitializer implements ApplicationRunner {

    /**
     * 幂等唯一索引名（与历史注解索引同名，便于升级时识别与替换）
     */
    private static final String IDEMPOTENCY_INDEX = "uk_plan_idempotency";

    /**
     * 旧版本建过的非唯一同名索引名
     */
    private static final String LEGACY_IDEMPOTENCY_INDEX = "idx_plan_idempotency";

    /**
     * 回填批次大小：实例量大时避免单次 updateMulti 长时间占用连接与锁
     */
    private static final int BACKFILL_BATCH = 500;

    @Autowired
    private MongoTemplate mongoTemplate;

    /**
     * 是否在启动时初始化索引：滚动发布/多副本同时启动时，可临时关闭再单独执行一次，避免互相删建索引
     */
    @org.springframework.beans.factory.annotation.Value("${task.mongo.index-init-enabled:true}")
    private boolean indexInitEnabled;

    @Override
    public void run(ApplicationArguments args) {
        if (!indexInitEnabled) {
            log.info("已通过 task.mongo.index-init-enabled=false 跳过索引初始化");
            return;
        }
        //实例幂等索引：必须先清理历史索引并回填标记，否则失败实例将永久占用幂等键
        dropLegacyIdempotencyIndex();
        backfillIdempotencyActive();
        try {
            //部分唯一索引：只约束「仍有效」的实例（WAITE/RUNNING/SUSPEND/SUCCESS），
            //FAIL/CANCEL 不参与索引，从而允许同一幂等键在失败后重跑。
            //部分索引的过滤条件只用等值判断，兼容 MongoDB 6.0 以下版本（低版本不支持 $in/$or）。
            mongoTemplate.indexOps(Inst.TABLE_NAME).ensureIndex(new Index()
                    .on("planId", Sort.Direction.ASC)
                    .on("idempotencyKey", Sort.Direction.ASC)
                    .named(IDEMPOTENCY_INDEX)
                    .unique()
                    .partial(PartialIndexFilter.of(Criteria.where("idempotencyActive").is(true))));
        } catch (Exception e) {
            log.warn("创建实例幂等索引失败（可能存在历史重复数据，可忽略）：{}", e.getMessage());
        }
        try {
            mongoTemplate.indexOps(Inst.TABLE_NAME).ensureIndex(new Index()
                    .on("state", Sort.Direction.ASC)
                    .on("createDate", Sort.Direction.DESC)
                    .named("idx_inst_state_date"));
        } catch (Exception e) {
            log.warn("创建实例状态索引失败（可忽略，不影响功能）：{}", e.getMessage());
        }
        try {
            mongoTemplate.indexOps(PlanVersion.TABLE_NAME).ensureIndex(new Index()
                    .on("planId", Sort.Direction.ASC)
                    .on("version", Sort.Direction.DESC)
                    .named("idx_plan_version"));
        } catch (Exception e) {
            log.warn("创建流程版本索引失败（可忽略，不影响功能）：{}", e.getMessage());
        }
        try {
            //草稿快照去重与保留策略按「planId + source + createDate」查询
            mongoTemplate.indexOps(PlanVersion.TABLE_NAME).ensureIndex(new Index()
                    .on("planId", Sort.Direction.ASC)
                    .on("source", Sort.Direction.ASC)
                    .on("createDate", Sort.Direction.DESC)
                    .named("idx_plan_version_time"));
        } catch (Exception e) {
            log.warn("创建流程版本时间索引失败（可忽略，不影响功能）：{}", e.getMessage());
        }
        try {
            mongoTemplate.indexOps(PlanSchedule.TABLE_NAME).ensureIndex(new Index()
                    .on("enabled", Sort.Direction.ASC)
                    .named("idx_schedule_enabled"));
        } catch (Exception e) {
            log.warn("创建调度配置索引失败（可忽略，不影响功能）：{}", e.getMessage());
        }
    }

    /**
     * 旧的幂等索引有两种不合规形态：注解创建的「全量唯一」与早期代码创建的「非唯一」。
     * 只有「唯一 + 带 partialFilterExpression」才是当前期望形态，其余一律删除后重建。
     */
    private void dropLegacyIdempotencyIndex() {
        try {
            List<IndexInfo> infos = mongoTemplate.indexOps(Inst.TABLE_NAME).getIndexInfo();
            for (IndexInfo info : infos) {
                if (info == null || info.getName() == null) {
                    continue;
                }
                boolean target = IDEMPOTENCY_INDEX.equals(info.getName());
                boolean legacy = LEGACY_IDEMPOTENCY_INDEX.equals(info.getName());
                if (!target && !legacy) {
                    continue;
                }
                boolean expected = target && info.isUnique() && StrUtil.isNotEmpty(info.getPartialFilterExpression());
                if (!expected) {
                    mongoTemplate.indexOps(Inst.TABLE_NAME).dropIndex(info.getName());
                    log.info("已删除不合规的幂等索引：{}", info.getName());
                }
            }
        } catch (Exception e) {
            log.warn("检查历史幂等索引失败（可忽略）：{}", e.getMessage());
        }
    }

    /**
     * 为存量实例回填幂等占位标记：有效状态置 true，终态失败/取消置 false。
     * 回填失败不阻塞启动，新实例写入时也会带上该字段。
     */
    private void backfillIdempotencyActive() {
        try {
            backfillByState(true, Arrays.asList(Inst.STATE_WAITE, Inst.STATE_RUNNING,
                    Inst.STATE_SUSPEND, Inst.STATE_SUCCESS));
            backfillByState(false, Arrays.asList(Inst.STATE_FAIL, Inst.STATE_CANCEL));
        } catch (Exception e) {
            log.warn("回填实例幂等标记失败（可忽略）：{}", e.getMessage());
        }
    }

    /**
     * 分批回填：每批只取 id 再批量更新，避免一次性扫描整表拖长启动时间。
     * 更新后文档不再命中查询条件，因此循环会自然收敛。
     */
    private void backfillByState(boolean active, List<String> states) {
        Criteria criteria = Criteria.where("idempotencyKey").ne(null)
                .and("state").in(states)
                .and("idempotencyActive").ne(active);
        Update update = new Update().set("idempotencyActive", active);
        int total = 0;
        while (true) {
            List<Inst> docs = mongoTemplate.find(new Query(criteria).limit(BACKFILL_BATCH), Inst.class);
            if (docs.isEmpty()) {
                break;
            }
            List<String> ids = docs.stream().map(Inst::getId).collect(java.util.stream.Collectors.toList());
            mongoTemplate.updateMulti(new Query(Criteria.where("id").in(ids)), update, Inst.class);
            total += ids.size();
            if (docs.size() < BACKFILL_BATCH) {
                break;
            }
        }
        if (total > 0) {
            log.info("回填实例幂等标记完成, active={}, count={}", active, total);
        }
    }
}
