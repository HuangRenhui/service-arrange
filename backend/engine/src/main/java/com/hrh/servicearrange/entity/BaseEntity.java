package com.hrh.servicearrange.entity;

/**
 * @author huangrenhui
 * @flow
 */

import org.bson.types.ObjectId;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Field;

import java.util.Date;

public class BaseEntity {
    @Id
    @Field("id")
    protected String id;
    @Field("createDate")
    protected Date createDate;
    @Field("modifyDate")
    protected Date modifyDate;
    public String getId() {
        return id;
    }
    public void setId(String id) {
        this.id = id;
    }
    public Date getCreateDate() {
        return createDate;
    }
    public void setCreateDate(Date createDate) {
        this.createDate = createDate;
    }
    public Date getModifyDate() {
        return modifyDate;
    }
    public void setModifyDate(Date modifyDate) {
        this.modifyDate = modifyDate;
    }

    /**
     * 统一在落库前生成 24 位字符串主键。
     * <p>
     * 若留空交给 Mongo 驱动生成，首次保存会写入 ObjectId 类型的 {@code _id}，
     * 后续再次保存同一实体又会写入 String 类型 {@code _id}，导致同一业务 id 出现两条文档，
     * 且 {@code findById(String)} 查不到首次保存的任务，结果消息被当作“任务不存在”丢弃。
     * 由 MongoTemplate 的 BeforeConvertCallback 在落库前调用。
     */
    public void ensureId() {
        if (id == null || id.trim().isEmpty()) {
            id = ObjectId.get().toHexString();
        }
    }
}
