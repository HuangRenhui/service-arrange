package com.hrh.servicearrange.service;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hrh.servicearrange.dao.InstLogDao;
import com.hrh.servicearrange.dao.PlanScheduleDao;
import com.hrh.servicearrange.entity.Inst;
import com.hrh.servicearrange.entity.InstLog;
import com.hrh.servicearrange.entity.PlanSchedule;
import com.hrh.servicearrange.vo.InstRunParamsVo;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronSequenceGenerator;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.HashMap;
import java.util.List;

/**
 * 流程定时触发。
 * <p>
 * 每 30 秒扫描一次启用的调度配置，按 cron 计算「应触发时间」与上次触发时间比较，
 * 命中后先在数据库原子抢占本次触发时刻，再拉起实例——多节点同时轮询时只有一个节点能抢到。
 * 幂等键用「调度 id + 应触发时刻」，即使抢占与投递之间发生重试也不会重复起流。
 */
@Slf4j
@Service
public class ScheduleTriggerService {

    @Autowired
    private PlanScheduleDao planScheduleDao;
    @Autowired
    private InstRunService instRunService;
    @Autowired
    private InstLogDao instLogDao;
    @Autowired
    private MongoTemplate mongoTemplate;

    @Scheduled(fixedDelayString = "${task.schedule.poll-interval-ms:30000}", initialDelay = 10000)
    public void poll() {
        List<PlanSchedule> enabled = planScheduleDao.findByEnabled(true);
        if (enabled == null || enabled.isEmpty()) {
            return;
        }
        Date now = new Date();
        for (PlanSchedule schedule : enabled) {
            try {
                Date scheduledTime = nextDueTime(schedule, now);
                if (scheduledTime == null) {
                    continue;
                }
                Date previousTriggerDate = schedule.getLastTriggerDate();
                PlanSchedule claimed = claim(schedule, scheduledTime);
                if (claimed == null) {
                    //其它节点已经抢占本次触发，跳过，避免多实例重复执行
                    log.debug("调度已被其它节点抢占 scheduleId={}, scheduledTime={}", schedule.getId(), scheduledTime);
                    continue;
                }
                trigger(claimed, scheduledTime, true, previousTriggerDate);
            } catch (Exception e) {
                log.warn("定时触发失败 scheduleId={}：{}", schedule.getId(), e.getMessage());
            }
        }
    }

    /**
     * 手工触发一次：不推进 cron 计时基准，避免影响后续定时触发。
     */
    public Inst trigger(PlanSchedule schedule, Date triggerTime) {
        return trigger(schedule, triggerTime, false, null);
    }

    /**
     * 判断触发失败是否值得下一轮重试：配置/状态类错误不重试，其余（DB 抖动、正在运行）回滚后重试。
     */
    private boolean shouldRetryTrigger(RuntimeException e) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (e instanceof IllegalArgumentException && !message.contains("正在运行")) {
            return false;
        }
        return true;
    }

    /**
     * 回滚抢占：只有 lastTriggerDate 仍是本次抢占写入的值才回滚，避免覆盖其它节点的新抢占。
     */
    private void rollbackClaim(PlanSchedule claimed, Date previousTriggerDate) {
        try {
            Date claimedValue = claimed.getLastTriggerDate();
            Criteria criteria = Criteria.where("id").is(claimed.getId()).and("lastTriggerDate").is(claimedValue);
            Update update = new Update();
            if (previousTriggerDate == null) {
                update.unset("lastTriggerDate");
            } else {
                update.set("lastTriggerDate", previousTriggerDate);
            }
            update.set("modifyDate", new Date());
            mongoTemplate.updateFirst(new Query(criteria), update, PlanSchedule.class);
            log.warn("定时触发失败，已回退调度时间以便下一轮重试 scheduleId={}", claimed.getId());
        } catch (Exception e) {
            log.warn("回退调度时间失败 scheduleId={}：{}", claimed.getId(), e.getMessage());
        }
    }

    /**
     * 触发一次并写调度记录。
     *
     * @param scheduled 已完成抢占的调度配置
     * @param fireTime  触发时刻（定时触发为 cron 应触发时刻，手工触发为当前时间）
     * @param timed     是否定时触发
     */
    private Inst trigger(PlanSchedule scheduled, Date fireTime, boolean timed, Date previousTriggerDate) {
        if (scheduled == null || StrUtil.isEmpty(scheduled.getPlanId())) {
            throw new IllegalArgumentException("调度缺少 planId");
        }
        JSONObject inputObj = JSONUtil.createObj();
        if (StrUtil.isNotEmpty(scheduled.getInputsJson())) {
            try {
                inputObj = JSONUtil.parseObj(scheduled.getInputsJson());
            } catch (Exception e) {
                log.warn("调度入参不是合法 JSON，按空入参触发 scheduleId={}", scheduled.getId());
            }
        }
        Date fireMoment = fireTime == null ? new Date() : fireTime;
        String idempotencyKey = "schedule:" + scheduled.getId() + ":" + fireMoment.getTime();

        InstRunParamsVo params = new InstRunParamsVo();
        params.setOptType("run");
        params.setSync(false);
        InstRunService.RunResult result;
        try {
            result = instRunService.run(scheduled.getPlanId(), params, inputObj,
                    idempotencyKey, new HashMap<>(), null);
        } catch (RuntimeException e) {
            //实例没创建成功时把抢占的触发时刻回滚，避免「抢占成功但起流失败」把本次调度永久吞掉。
            //配置类错误（停用/未发布/参数非法）不回滚，否则会每轮重试刷告警；「正在运行中」代表本次该跳过，
            //回滚后下一轮如果实例已结束会自然补触发。
            if (timed && shouldRetryTrigger(e)) {
                rollbackClaim(scheduled, previousTriggerDate);
            }
            throw e;
        }
        Inst inst = result.getInst();

        //只更新最近实例与时间戳，不整对象回写，避免覆盖抢占时写入的 lastTriggerDate
        try {
            mongoTemplate.updateFirst(new Query(Criteria.where("id").is(scheduled.getId())),
                    new Update().set("lastInstId", inst.getId()).set("modifyDate", new Date()),
                    PlanSchedule.class);
        } catch (Exception e) {
            log.warn("更新调度触发记录失败 scheduleId={}：{}", scheduled.getId(), e.getMessage());
        }
        instLogDao.save(new InstLog(inst.getId(), scheduled.getPlanId(), null, null, InstLog.LEVEL_INFO,
                (timed ? "定时触发" : "手工触发") + "，scheduleId=" + scheduled.getId()
                        + "，cron=" + scheduled.getCron()));
        return inst;
    }

    /**
     * 原子抢占本次触发：只有 lastTriggerDate 仍等于读取时的值，才能把它推进到应触发时刻。
     * 多节点同时轮询时只有一个节点能更新成功，其余节点拿到 null。
     */
    private PlanSchedule claim(PlanSchedule schedule, Date scheduledTime) {
        Criteria criteria = Criteria.where("id").is(schedule.getId());
        if (schedule.getLastTriggerDate() == null) {
            criteria.and("lastTriggerDate").is(null);
        } else {
            criteria.and("lastTriggerDate").is(schedule.getLastTriggerDate());
        }
        Update update = new Update().set("lastTriggerDate", scheduledTime).set("modifyDate", new Date());
        return mongoTemplate.findAndModify(new Query(criteria), update,
                new FindAndModifyOptions().returnNew(true), PlanSchedule.class);
    }

    /**
     * 判断当前是否应触发：cron 的下一次触发时间（相对上次触发）已到达。
     */
    boolean shouldTrigger(PlanSchedule schedule, Date now) {
        return nextDueTime(schedule, now) != null;
    }

    /**
     * 计算本次应触发的时刻（cron 的下一次时间），未到期返回 null。
     */
    Date nextDueTime(PlanSchedule schedule, Date now) {
        if (schedule == null || StrUtil.isEmpty(schedule.getCron())) {
            return null;
        }
        CronSequenceGenerator generator = new CronSequenceGenerator(schedule.getCron());
        Date base = schedule.getLastTriggerDate() == null ? schedule.getCreateDate() : schedule.getLastTriggerDate();
        if (base == null) {
            // 没有历史时间时，用「当前时间 - 1 分钟」作为基准，最多追一分钟
            base = new Date(now.getTime() - 60000L);
        }
        Date next = generator.next(base);
        return next != null && !next.after(now) ? next : null;
    }
}
