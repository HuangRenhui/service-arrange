package com.hrh.servicearrange.controller;

import com.hrh.servicearrange.dao.PlanDao;
import com.hrh.servicearrange.dao.PlanVersionDao;
import com.hrh.servicearrange.entity.Plan;
import com.hrh.servicearrange.entity.PlanVersion;
import com.hrh.servicearrange.vo.ApiResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Date;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/plan")
public class PlanController {

    @Autowired
    private PlanDao planDao;
    @Autowired
    private PlanVersionDao planVersionDao;
    @Autowired
    private MongoTemplate mongoTemplate;

    /**
     * 每个流程最多保留的「保存草稿」快照数；发布/回滚快照永久保留。
     */
    @Value("${servea.plan-version-keep:100}")
    private int planVersionKeep;

    @PostMapping("/save")
    public Map<String, Object> save(@RequestBody Plan plan) {
        Date now = new Date();
        if (StringUtils.isEmpty(plan.getId())) {
            plan.setCreateDate(now);
        } else {
            planDao.findById(plan.getId()).ifPresent(old -> {
                if (plan.getCreateDate() == null) {
                    plan.setCreateDate(old.getCreateDate());
                }
                if (plan.getVersion() == null) {
                    plan.setVersion(old.getVersion() == null ? 1 : old.getVersion() + 1);
                }
            });
        }
        plan.setModifyDate(now);
        if (plan.getVersion() == null) {
            plan.setVersion(1);
        }
        if (StringUtils.isEmpty(plan.getStatus())) {
            plan.setStatus(Plan.STATUS_DRAFT);
        }
        Plan saved = planDao.save(plan);
        snapshot(saved, PlanVersion.SOURCE_SAVE);
        return ApiResponse.ok(saved);
    }

    @PostMapping("/publish")
    public Map<String, Object> publish(@RequestParam String id) {
        Plan plan = planDao.findById(id).orElseThrow(() -> new IllegalArgumentException("流程不存在"));
        if (StringUtils.isEmpty(plan.getDsl())) {
            throw new IllegalArgumentException("空 DSL 不能发布");
        }
        plan.setStatus(Plan.STATUS_PUBLISHED);
        plan.setVersion(plan.getVersion() == null ? 1 : plan.getVersion() + 1);
        plan.setModifyDate(new Date());
        Plan saved = planDao.save(plan);
        snapshot(saved, PlanVersion.SOURCE_PUBLISH);
        return ApiResponse.ok(saved);
    }

    @PostMapping("/disable")
    public Map<String, Object> disable(@RequestParam String id) {
        Plan plan = planDao.findById(id).orElseThrow(() -> new IllegalArgumentException("流程不存在"));
        plan.setStatus(Plan.STATUS_DISABLED);
        plan.setModifyDate(new Date());
        return ApiResponse.ok(planDao.save(plan));
    }

    @PostMapping("/delete")
    public Map<String, Object> delete(@RequestBody List<String> ids) {
        if (ids != null) {
            ids.forEach(id -> planDao.deleteById(id));
        }
        return ApiResponse.ok("success");
    }

    @GetMapping("/findById")
    public Map<String, Object> findById(@RequestParam String id) {
        return ApiResponse.ok(planDao.findById(id).orElse(null));
    }

    /**
     * 流程列表：默认第 1 页、每页 50 条，单页上限 200，按创建时间倒序。
     * <p>
     * 响应体保持数组结构，总数通过 {@code X-Total-Count} 响应头返回。
     */
    @GetMapping("/list")
    public ResponseEntity<Map<String, Object>> list(@RequestParam(required = false, defaultValue = "1") Integer page,
                                                    @RequestParam(required = false, defaultValue = "50") Integer size) {
        int pageNo = Math.max(1, page == null ? 1 : page);
        int pageSize = Math.min(200, Math.max(1, size == null ? 50 : size));
        Query query = new Query();
        long total = mongoTemplate.count(query, Plan.class);
        query.with(Sort.by(Sort.Direction.DESC, "createDate"))
                .skip(((long) pageNo - 1) * pageSize)
                .limit(pageSize);
        List<Plan> list = mongoTemplate.find(query, Plan.class);
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(total))
                .body(ApiResponse.ok(list));
    }

    /**
     * 版本快照列表（按版本倒序）。
     */
    @GetMapping("/versions")
    public Map<String, Object> versions(@RequestParam String id) {
        return ApiResponse.ok(planVersionDao.findByPlanIdOrderByVersionDesc(id));
    }

    /**
     * 配置灰度：指定灰度版本与流量百分比；percent=0 表示关闭灰度。
     */
    @PostMapping("/gray")
    public Map<String, Object> gray(@RequestParam String id,
                                    @RequestParam(required = false) Integer version,
                                    @RequestParam(defaultValue = "0") Integer percent) {
        Plan plan = planDao.findById(id).orElseThrow(() -> new IllegalArgumentException("流程不存在"));
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("灰度百分比必须在 0~100 之间");
        }
        if (percent > 0) {
            if (version == null) {
                throw new IllegalArgumentException("开启灰度必须指定 version");
            }
            //只允许灰度到「已发布」快照，避免把只保存未发布的草稿放给线上
            boolean exists = planVersionDao.findByPlanIdAndVersionOrderByCreateDateDesc(id, version).stream()
                    .anyMatch(v -> PlanVersion.SOURCE_PUBLISH.equals(v.getSource()));
            if (!exists) {
                throw new IllegalArgumentException("灰度版本快照不存在或不是发布版本：" + version);
            }
        }
        plan.setGrayVersion(percent > 0 ? version : null);
        plan.setGrayPercent(percent);
        plan.setModifyDate(new Date());
        return ApiResponse.ok(planDao.save(plan));
    }

    /**
     * 回滚到指定快照：把快照 DSL 写回 Plan，并生成一个更高版本号的新草稿。
     */
    @PostMapping("/rollback")
    public Map<String, Object> rollback(@RequestParam String id, @RequestParam Integer version) {
        Plan plan = planDao.findById(id).orElseThrow(() -> new IllegalArgumentException("流程不存在"));
        PlanVersion snapshot = planVersionDao.findByPlanIdAndVersionOrderByCreateDateDesc(id, version)
                .stream().findFirst().orElse(null);
        if (snapshot == null) {
            throw new IllegalArgumentException("版本快照不存在：" + version);
        }
        snapshot(plan, PlanVersion.SOURCE_ROLLBACK);
        plan.setDsl(snapshot.getDsl());
        plan.setName(StringUtils.isEmpty(snapshot.getName()) ? plan.getName() : snapshot.getName());
        plan.setStatus(Plan.STATUS_DRAFT);
        plan.setVersion(plan.getVersion() == null ? 1 : plan.getVersion() + 1);
        plan.setModifyDate(new Date());
        return ApiResponse.ok(planDao.save(plan));
    }

    private void snapshot(Plan plan, String source) {
        if (plan == null || StringUtils.isEmpty(plan.getDsl())) {
            return;
        }
        //草稿保存先去重：DSL/名称/状态都没变时不再新增快照，避免设计器高频保存导致版本表无限膨胀
        if (PlanVersion.SOURCE_SAVE.equals(source)) {
            PlanVersion latest = planVersionDao.findFirstByPlanIdOrderByCreateDateDesc(plan.getId());
            if (latest != null && PlanVersion.SOURCE_SAVE.equals(latest.getSource())
                    && java.util.Objects.equals(latest.getDsl(), plan.getDsl())
                    && java.util.Objects.equals(latest.getName(), plan.getName())
                    && java.util.Objects.equals(latest.getStatus(), plan.getStatus())) {
                return;
            }
        }
        PlanVersion version = new PlanVersion();
        version.setPlanId(plan.getId());
        version.setVersion(plan.getVersion() == null ? 1 : plan.getVersion());
        version.setName(plan.getName());
        version.setDsl(plan.getDsl());
        version.setStatus(plan.getStatus());
        version.setEnv(plan.getEnv());
        version.setOperator(plan.getOwner());
        version.setSource(source);
        version.setCreateDate(new Date());
        version.setModifyDate(new Date());
        planVersionDao.save(version);
        pruneSaveSnapshots(plan.getId());
    }

    /**
     * 只清理草稿快照，保留最近 {@code servea.plan-version-keep} 条；发布/回滚快照不受影响。
     */
    private void pruneSaveSnapshots(String planId) {
        int keep = Math.max(10, planVersionKeep);
        Query query = new Query(Criteria.where("planId").is(planId)
                .and("source").is(PlanVersion.SOURCE_SAVE))
                .with(Sort.by(Sort.Direction.DESC, "createDate"))
                .skip(keep);
        List<PlanVersion> outdated = mongoTemplate.find(query, PlanVersion.class);
        if (!outdated.isEmpty()) {
            planVersionDao.deleteAll(outdated);
        }
    }
}
