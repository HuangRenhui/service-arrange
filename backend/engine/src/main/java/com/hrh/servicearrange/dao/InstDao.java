package com.hrh.servicearrange.dao;

import com.hrh.servicearrange.entity.Inst;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;

import java.util.Collection;
import java.util.List;

public interface InstDao extends MongoRepository<Inst, String> {

    @Query(value = "{ 'id' : ?0 }", fields = "{ 'state' : 1}")
    Inst findStateById(String id);

    @Query(value = "{ 'id' : ?0 }", fields = "{ 'sync' : 1}")
    Inst findSyncById(String id);

    @Query(value = "{ 'id' : ?0 }", fields = "{ 'outputs' : 1}")
    Inst findOutputsById(String id);

    List<Inst> findByPlanId(String planId);

    Inst findFirstByPlanIdAndIdempotencyKeyOrderByCreateDateDesc(String planId, String idempotencyKey);

    /**
     * 查询仍然有效的幂等实例：排除失败/取消，避免历史失败记录遮蔽正在运行的实例。
     */
    Inst findFirstByPlanIdAndIdempotencyKeyAndStateNotInOrderByCreateDateDesc(String planId, String idempotencyKey,
                                                                             Collection<String> states);
}
