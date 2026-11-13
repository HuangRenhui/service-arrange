package com.hrh.servicearrange.service;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hrh.servicearrange.config.OrchestrationProperties;
import com.hrh.servicearrange.convert.StartTask;
import com.hrh.servicearrange.dao.InstDao;
import com.hrh.servicearrange.dao.PlanDao;
import com.hrh.servicearrange.dao.PlanVersionDao;
import com.hrh.servicearrange.dao.TaskDao;
import com.hrh.servicearrange.entity.Inst;
import com.hrh.servicearrange.entity.Plan;
import com.hrh.servicearrange.entity.PlanVersion;
import com.hrh.servicearrange.entity.Task;
import com.hrh.servicearrange.lock.PlanRunLock;
import com.hrh.servicearrange.mq.TaskProductor;
import com.hrh.servicearrange.parser.DslParser;
import com.hrh.servicearrange.utils.TraceContext;
import com.hrh.servicearrange.vo.InstRunParamsVo;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.support.StandardMultipartHttpServletRequest;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 实例启动编排：幂等命中判断、实例落库、流程准入、文件落盘、开始节点投递与失败回收。
 * <p>
 * 这些步骤顺序敏感（先落库拿 id → 抢锁 → 文件落盘 → 投递开始节点），集中在一处避免控制器与编排细节耦合。
 *
 * @author huangrenhui
 */
@Slf4j
@Service
public class InstRunService {

    @Autowired
    private DslParser dslParser;
    @Autowired
    private InstDao instDao;
    @Autowired
    private StartTask startTask;
    @Autowired
    private TaskDao taskDao;
    @Autowired
    private TaskProductor taskProductor;
    @Autowired
    private PlanDao planDao;
    @Autowired
    private PlanVersionDao planVersionDao;
    @Autowired
    private OrchestrationProperties orchestration;
    @Autowired
    private PlanRunLock planRunLock;
    @Autowired
    private InstFileService instFileService;

    /**
     * 创建并启动实例。
     *
     * @param planId           流程 id
     * @param params           运行参数（含 optType / sync / instName）
     * @param paramObj         已按 schema 转换的入参
     * @param idempotencyKey   幂等键，可为空
     * @param headerParams     请求头，写入实例用于排查
     * @param multipartRequest 为空的 multipart 请求表示无文件入参
     * @return 实例与是否幂等命中
     */
    public RunResult run(String planId, InstRunParamsVo params, JSONObject paramObj, String idempotencyKey,
                         Map<String, String> headerParams, StandardMultipartHttpServletRequest multipartRequest) {
        return run(planId, params, paramObj, idempotencyKey, headerParams, multipartRequest, 0);
    }

    /**
     * 创建并启动实例（带子流程深度）。
     *
     * @param subflowDepth 子流程嵌套深度：顶层调用传 0，父实例创建子实例时传「父深度 + 1」
     */
    public RunResult run(String planId, InstRunParamsVo params, JSONObject paramObj, String idempotencyKey,
                         Map<String, String> headerParams, StandardMultipartHttpServletRequest multipartRequest,
                         int subflowDepth) {
        if (StringUtils.isEmpty(planId)) {
            throw new IllegalArgumentException("planId 不能为空");
        }
        //planId 会参与 classpath 资源名拼接，所有入口统一限制字符集，避免 ../ 之类的路径穿越
        if (planId.contains("..") || !planId.matches("[A-Za-z0-9_.-]{1,64}")) {
            throw new IllegalArgumentException("planId 不合法，仅允许字母、数字、下划线、点和短横线，长度 1~64：" + planId);
        }
        //幂等优先：命中有效实例直接返回，不再走流程门禁与 DSL 解析，
        //避免流程后来被停用/改状态时，携带旧幂等键的重放请求变成报错
        if (!StringUtils.isEmpty(idempotencyKey)) {
            Inst existed = findActiveIdempotentInst(planId, idempotencyKey);
            if (existed != null) {
                return new RunResult(existed, true);
            }
        }
        //流程元数据与门禁：定时触发与子流程不经过 InstController，必须在这里统一校验
        Plan planMeta = planDao.findById(planId).orElse(null);
        String dsl = resolveDsl(planId, params.getDsl(), planMeta,
                firstHeader(headerParams, "x-caller-app"), idempotencyKey);
        //dsl解析
        Inst inst = dslParser.parser(dsl);
        inst.setPlanId(planId);
        inst.setOptType(params.getOptType());
        inst.setSync(params.getSync());
        inst.setDslInputParams(JSONUtil.toJsonStr(paramObj));
        Date date = new Date();
        inst.setCreateDate(date);
        inst.setModifyDate(date);
        inst.setHeaderParams(headerParams);
        inst.setTraceId(TraceContext.getOrCreate());
        inst.setIdempotencyKey(idempotencyKey);
        //带幂等键的实例才占用幂等唯一索引；失败/取消时释放，允许同一键重跑
        inst.setIdempotencyActive(StringUtils.isEmpty(idempotencyKey) ? null : Boolean.TRUE);
        inst.setCallerApp(firstHeader(headerParams, "x-caller-app"));
        //子流程深度必须落库：子实例的节点在另一个消费线程/节点执行，ThreadLocal 传不过去
        inst.setSubflowDepth(subflowDepth > 0 ? subflowDepth : null);
        if (planMeta != null) {
            inst.setPlanVersion(planMeta.getVersion());
            inst.setEnv(planMeta.getEnv());
        }
        try {
            instDao.save(inst);
        } catch (DuplicateKeyException e) {
            //并发提交同一幂等键：上面的查询可能都没命中，由唯一索引兜底，回读已存在实例并返回
            if (!StringUtils.isEmpty(idempotencyKey)) {
                Inst existed = findActiveIdempotentInst(planId, idempotencyKey);
                if (existed != null) {
                    return new RunResult(existed, true);
                }
            }
            throw e;
        }
        //流程准入：同一 planId 同时只允许一个运行中实例（ZK 原子抢占，抢不到直接 400）
        boolean lockHeld = acquireRunLock(inst, planId);
        try {
            //上传文件落盘：实例 id 已生成，文件按实例目录存放，参数值回填 local:// 地址
            if (null != multipartRequest) {
                instFileService.storeUploadFiles(multipartRequest, inst.getId(), paramObj);
                inst.setDslInputParams(JSONUtil.toJsonStr(paramObj));
                inst.setModifyDate(new Date());
                instDao.save(inst);
            }
            //开始运行实例
            if (isRun(params.getOptType())) {
                start(inst);
            }
        } catch (RuntimeException e) {
            //运行启动失败：WAITE 态的半成品实例连同文件一起回收；已进入 RUNNING 的保留，由人工取消释放锁
            if (!Inst.STATE_RUNNING.equals(inst.getState())) {
                instFileService.deleteByInstId(inst.getId());
                instDao.deleteById(inst.getId());
                if (lockHeld) {
                    planRunLock.release(planId, inst.getId());
                }
                log.warn("实例启动失败，已回收半成品实例, planId={}, instId={}", planId, inst.getId());
            }
            throw e;
        }
        return new RunResult(inst, false);
    }

    /**
     * 查询仍然有效的幂等实例（失败/取消视为已释放，可按同一键重跑）。
     */
    private Inst findActiveIdempotentInst(String planId, String idempotencyKey) {
        return instDao.findFirstByPlanIdAndIdempotencyKeyAndStateNotInOrderByCreateDateDesc(
                planId, idempotencyKey, java.util.Arrays.asList(Inst.STATE_FAIL, Inst.STATE_CANCEL));
    }

    /**
     * 解析可执行 DSL 并统一执行流程门禁。
     * <p>
     * 所有入口（HTTP、定时调度、子流程）都走这里：停用流程一律拒绝，开启 require-published 时只放行已发布流程；
     * 未提供 DSL 时从 Plan 读取，本地 classpath 调试则由调用方显式传入 DSL。
     */
    private String resolveDsl(String planId, String providedDsl, Plan plan, String callerApp, String idempotencyKey) {
        if (plan == null) {
            if (orchestration != null && orchestration.isRequirePublished()) {
                throw new IllegalArgumentException("流程不存在或未发布，planId=" + planId);
            }
            if (StringUtils.isEmpty(providedDsl)) {
                throw new IllegalArgumentException("找不到流程 DSL，planId=" + planId);
            }
            return providedDsl;
        }
        if (Plan.STATUS_DISABLED.equals(plan.getStatus())) {
            throw new IllegalArgumentException("流程已停用，无法运行");
        }
        if (orchestration != null && orchestration.isRequirePublished()
                && !Plan.STATUS_PUBLISHED.equals(plan.getStatus())) {
            throw new IllegalArgumentException("仅允许运行已发布流程，当前状态=" + plan.getStatus());
        }
        //灰度优先：即使调用方已传入 DSL（HTTP 入口会预加载当前 DSL 做入参类型推断），
        //只要该流程开启了灰度，就统一用发布快照的 DSL，避免绕过灰度。
        String grayDsl = pickGrayDsl(plan, callerApp, idempotencyKey);
        if (!StringUtils.isEmpty(grayDsl)) {
            return grayDsl;
        }
        if (!StringUtils.isEmpty(providedDsl)) {
            //未开启灰度时使用调用方 DSL（本地 classpath 调试场景）
            return providedDsl;
        }
        if (StringUtils.isEmpty(plan.getDsl())) {
            throw new IllegalArgumentException("流程未配置 DSL，planId=" + planId);
        }
        return plan.getDsl();
    }

    /**
     * 灰度选版：按百分比命中指定版本的「已发布」快照。
     * <p>
     * 只认 {@code source=PUBLISH} 的快照，避免把「只保存未发布」的草稿放给线上；
     * 分流键优先取调用方标识（x-caller-app），其次幂等键，保证同一调用方稳定落在同一版本，
     * 两者都没有时才随机（仅用于人工验证）。
     */
    private String pickGrayDsl(Plan plan, String callerApp, String idempotencyKey) {
        if (plan == null || planVersionDao == null) {
            return null;
        }
        Integer percent = plan.getGrayPercent();
        Integer grayVersion = plan.getGrayVersion();
        if (percent == null || percent <= 0 || grayVersion == null) {
            return null;
        }
        if (!hitGray(plan.getId(), percent, callerApp, idempotencyKey)) {
            return null;
        }
        return planVersionDao.findByPlanIdAndVersionOrderByCreateDateDesc(plan.getId(), grayVersion).stream()
                .filter(v -> PlanVersion.SOURCE_PUBLISH.equals(v.getSource()))
                .map(PlanVersion::getDsl)
                .filter(dsl -> !StringUtils.isEmpty(dsl))
                .findFirst()
                .orElse(null);
    }

    /**
     * 灰度命中判定：同一个调用方在多次运行中落在同一版本，避免同一业务方两版之间抖动。
     */
    private boolean hitGray(String planId, int percent, String callerApp, String idempotencyKey) {
        if (percent >= 100) {
            return true;
        }
        String key = StringUtils.isEmpty(callerApp) ? idempotencyKey : callerApp;
        int bucket;
        if (StringUtils.isEmpty(key)) {
            bucket = ThreadLocalRandom.current().nextInt(100);
        } else {
            bucket = Math.floorMod((planId + "|" + key).hashCode(), 100);
        }
        return bucket < percent;
    }

    /**
     * 从虚拟开始节点投递任务。
     */
    private void start(Inst inst) {
        String startId = inst.getRoots() == null ? null : inst.getRoots().stream().findFirst().orElse(null);
        if (startId == null || inst.getNodeMap() == null || inst.getNodeMap().get(startId) == null) {
            throw new IllegalArgumentException("DSL 缺少可用的开始节点");
        }
        inst.setStarDate(new Date());
        inst.setState(Inst.STATE_RUNNING);
        instDao.save(inst);
        Task task = startTask.convert(inst.getNodeMap().get(startId), inst);
        taskDao.save(task);
        //mq发送开始运行
        taskProductor.sendTaskResult(task);
    }

    /**
     * 抢流程运行准入锁。
     * <p>
     * 命中已运行实例时删除刚创建的实例并抛 400「流程正在运行中」；
     * ZooKeeper 不可用时回退按库内状态校验，库内也没有运行中实例则放行（fail-open，避免锁组件拖垮主链路）。
     *
     * @return 是否真正持锁（ZK 降级放行时返回 false）
     */
    private boolean acquireRunLock(Inst inst, String planId) {
        if (!isRun(inst.getOptType()) || orchestration == null || !orchestration.isSingleRunningPerPlan()) {
            return false;
        }
        PlanRunLock.Result result = planRunLock.tryLock(planId, inst.getId());
        if (result.isAcquired()) {
            return true;
        }
        String runningInstId = result.isZkUnavailable()
                ? findOtherRunningInstId(planId, inst.getId()) : result.getOwnerInstId();
        if (result.isZkUnavailable() && runningInstId == null) {
            log.warn("ZooKeeper 不可用且库内无运行中实例，放行本次运行, planId={}, instId={}", planId, inst.getId());
            return false;
        }
        instDao.deleteById(inst.getId());
        throw new IllegalArgumentException("流程正在运行中（实例 " + runningInstId + "），请等待结束或取消后再运行");
    }

    private String findOtherRunningInstId(String planId, String selfId) {
        try {
            List<Inst> insts = instDao.findByPlanId(planId);
            if (insts == null) {
                return null;
            }
            return insts.stream()
                    .filter(i -> i != null && !StringUtils.isEmpty(i.getId()) && !i.getId().equals(selfId))
                    .filter(i -> Inst.STATE_RUNNING.equals(i.getState()) || Inst.STATE_WAITE.equals(i.getState()))
                    .map(Inst::getId)
                    .findFirst()
                    .orElse(null);
        } catch (Exception e) {
            log.warn("查询流程运行中实例失败, planId={}, msg={}", planId, e.getMessage());
            return null;
        }
    }

    public boolean isRun(String optType) {
        return optType != null && optType.equalsIgnoreCase("run");
    }

    private String firstHeader(Map<String, String> headers, String name) {
        if (headers == null || StringUtils.isEmpty(name)) {
            return null;
        }
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    /**
     * 启动结果：实例本体 + 是否命中幂等。
     */
    public static class RunResult {

        private final Inst inst;

        private final boolean idempotentHit;

        public RunResult(Inst inst, boolean idempotentHit) {
            this.inst = inst;
            this.idempotentHit = idempotentHit;
        }

        public Inst getInst() {
            return inst;
        }

        public boolean isIdempotentHit() {
            return idempotentHit;
        }
    }
}
