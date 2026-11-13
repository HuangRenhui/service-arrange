package com.hrh.servicearrange.entity;

import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

import java.util.Date;

/**
 * 流程定时触发配置。
 * <p>
 * 每个流程可挂多条 cron；调度器按 {@code lastTriggerDate} 计算下一次触发时间，
 * 并用「调度 id + 触发时刻」做幂等键，避免多实例重复拉起实例。
 */
@Document(collection = PlanSchedule.TABLE_NAME)
public class PlanSchedule extends BaseEntity {

    public static final String TABLE_NAME = "SERVEA_PLAN_SCHEDULE";

    @Field("planId")
    private String planId;
    @Field("name")
    private String name;
    /**
     * Spring cron 表达式（6 位：秒 分 时 日 月 周）。
     */
    @Field("cron")
    private String cron;
    @Field("enabled")
    private Boolean enabled = true;
    /**
     * 触发时传给开始节点的入参（JSON 字符串）。
     */
    @Field("inputsJson")
    private String inputsJson;
    @Field("lastTriggerDate")
    private Date lastTriggerDate;
    @Field("lastInstId")
    private String lastInstId;
    @Field("creator")
    private String creator;

    public String getPlanId() {
        return planId;
    }

    public void setPlanId(String planId) {
        this.planId = planId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getCron() {
        return cron;
    }

    public void setCron(String cron) {
        this.cron = cron;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
    }

    public String getInputsJson() {
        return inputsJson;
    }

    public void setInputsJson(String inputsJson) {
        this.inputsJson = inputsJson;
    }

    public Date getLastTriggerDate() {
        return lastTriggerDate;
    }

    public void setLastTriggerDate(Date lastTriggerDate) {
        this.lastTriggerDate = lastTriggerDate;
    }

    public String getLastInstId() {
        return lastInstId;
    }

    public void setLastInstId(String lastInstId) {
        this.lastInstId = lastInstId;
    }

    public String getCreator() {
        return creator;
    }

    public void setCreator(String creator) {
        this.creator = creator;
    }
}
