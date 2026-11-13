package com.hrh.servicearrange.entity;

import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * 流程模型版本快照。
 * <p>
 * 每次发布或覆盖保存时写入一条快照，支持按版本查询与回滚；快照只增不改，保证可追溯。
 */
@Document(collection = PlanVersion.TABLE_NAME)
public class PlanVersion extends BaseEntity {

    public static final String TABLE_NAME = "SERVEA_PLAN_VERSION";

    /**
     * 快照来源：发布。只有该来源的快照才允许被灰度选中，避免把「只保存未发布」的草稿放到线上。
     */
    public static final String SOURCE_PUBLISH = "PUBLISH";
    public static final String SOURCE_SAVE = "SAVE";
    public static final String SOURCE_ROLLBACK = "ROLLBACK";

    @Field("planId")
    private String planId;
    @Field("version")
    private Integer version;
    @Field("name")
    private String name;
    @Field("dsl")
    private String dsl;
    @Field("status")
    private String status;
    @Field("env")
    private String env;
    @Field("operator")
    private String operator;
    /**
     * 快照来源：PUBLISH 发布 / SAVE 保存 / ROLLBACK 回滚
     */
    @Field("source")
    private String source;

    public String getPlanId() {
        return planId;
    }

    public void setPlanId(String planId) {
        this.planId = planId;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDsl() {
        return dsl;
    }

    public void setDsl(String dsl) {
        this.dsl = dsl;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getEnv() {
        return env;
    }

    public void setEnv(String env) {
        this.env = env;
    }

    public String getOperator() {
        return operator;
    }

    public void setOperator(String operator) {
        this.operator = operator;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }
}
