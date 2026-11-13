package com.hrh.servicearrange.dao;

import com.hrh.servicearrange.entity.PlanVersion;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface PlanVersionDao extends MongoRepository<PlanVersion, String> {

    List<PlanVersion> findByPlanIdOrderByVersionDesc(String planId);

    /**
     * 最近一条快照：保存操作可用 DSL 去重，避免设计器高频保存把版本表撑爆。
     */
    PlanVersion findFirstByPlanIdOrderByCreateDateDesc(String planId);

    /**
     * 同一版本可能存在多条快照（重复发布/回滚），取最新一条即可，避免 non unique result。
     */
    List<PlanVersion> findByPlanIdAndVersionOrderByCreateDateDesc(String planId, Integer version);
}
