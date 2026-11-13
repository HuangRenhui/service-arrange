package com.hrh.servicearrange.controller;

import com.hrh.servicearrange.entity.InstLog;
import com.hrh.servicearrange.vo.ApiResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/instlog")
public class InstLogController {

    @Autowired
    private MongoTemplate mongoTemplate;

    /**
     * 实例日志：默认第 1 页、每页 50 条，单页上限 200，按时间正序返回。
     * <p>
     * 响应体保持数组结构，总数通过 {@code X-Total-Count} 响应头返回。
     */
    @GetMapping("/list")
    public ResponseEntity<Map<String, Object>> list(@RequestParam String instId,
                                                    @RequestParam(required = false) String nodeId,
                                                    @RequestParam(required = false, defaultValue = "1") Integer page,
                                                    @RequestParam(required = false, defaultValue = "50") Integer size) {
        int pageNo = Math.max(1, page == null ? 1 : page);
        int pageSize = Math.min(200, Math.max(1, size == null ? 50 : size));
        Query query = new Query(Criteria.where("instId").is(instId));
        if (!StringUtils.isEmpty(nodeId)) {
            query.addCriteria(Criteria.where("nodeId").is(nodeId));
        }
        long total = mongoTemplate.count(query, InstLog.class);
        query.with(Sort.by(Sort.Direction.ASC, "createDate"))
                .skip(((long) pageNo - 1) * pageSize)
                .limit(pageSize);
        List<InstLog> list = mongoTemplate.find(query, InstLog.class);
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(total))
                .body(ApiResponse.ok(list));
    }
}
