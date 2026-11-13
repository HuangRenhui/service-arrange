package com.hrh.servicearrange.dao;

import com.hrh.servicearrange.entity.PlanSchedule;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface PlanScheduleDao extends MongoRepository<PlanSchedule, String> {

    List<PlanSchedule> findByEnabled(Boolean enabled);

    List<PlanSchedule> findByPlanId(String planId);
}
