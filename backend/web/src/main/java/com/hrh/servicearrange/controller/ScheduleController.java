package com.hrh.servicearrange.controller;

import com.hrh.servicearrange.dao.PlanDao;
import com.hrh.servicearrange.dao.PlanScheduleDao;
import com.hrh.servicearrange.entity.Inst;
import com.hrh.servicearrange.entity.PlanSchedule;
import com.hrh.servicearrange.service.ScheduleTriggerService;
import com.hrh.servicearrange.vo.ApiResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.support.CronSequenceGenerator;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 流程定时触发配置。
 */
@RestController
@RequestMapping("/schedule")
public class ScheduleController {

    @Autowired
    private PlanScheduleDao planScheduleDao;
    @Autowired
    private PlanDao planDao;
    @Autowired
    private ScheduleTriggerService scheduleTriggerService;

    @PostMapping("/save")
    public Map<String, Object> save(@RequestBody PlanSchedule schedule) {
        if (StringUtils.isEmpty(schedule.getPlanId()) || planDao.findById(schedule.getPlanId()).orElse(null) == null) {
            throw new IllegalArgumentException("流程不存在：" + schedule.getPlanId());
        }
        if (StringUtils.isEmpty(schedule.getCron())) {
            throw new IllegalArgumentException("cron 不能为空");
        }
        //校验 cron 合法性，避免坏表达式拖垮调度线程
        new CronSequenceGenerator(schedule.getCron());
        Date now = new Date();
        if (StringUtils.isEmpty(schedule.getId())) {
            schedule.setCreateDate(now);
        }
        schedule.setModifyDate(now);
        if (schedule.getEnabled() == null) {
            schedule.setEnabled(true);
        }
        return ApiResponse.ok(planScheduleDao.save(schedule));
    }

    @PostMapping("/delete")
    public Map<String, Object> delete(@RequestBody List<String> ids) {
        if (ids != null) {
            ids.forEach(planScheduleDao::deleteById);
        }
        return ApiResponse.ok("success");
    }

    @GetMapping("/list")
    public Map<String, Object> list(@RequestParam(required = false) String planId) {
        List<PlanSchedule> list = StringUtils.isEmpty(planId)
                ? planScheduleDao.findAll() : planScheduleDao.findByPlanId(planId);
        return ApiResponse.ok(list);
    }

    /**
     * 立即触发一次（用于验证配置，不影响 cron 计时基准）。
     */
    @PostMapping("/trigger")
    public Map<String, Object> trigger(@RequestParam String id) {
        PlanSchedule schedule = planScheduleDao.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("调度不存在：" + id));
        Inst inst = scheduleTriggerService.trigger(schedule, new Date());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("scheduleId", id);
        data.put("instId", inst.getId());
        data.put("state", inst.getState());
        return ApiResponse.ok(data);
    }
}
