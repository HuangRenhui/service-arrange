package com.hrh.servicearrange.config;

import cn.hutool.core.util.StrUtil;
import com.hrh.servicearrange.entity.BaseEntity;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.ServerAddress;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.convert.CustomConversions;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.WriteConcernResolver;
import org.springframework.data.mongodb.core.convert.DbRefResolver;
import org.springframework.data.mongodb.core.convert.DefaultDbRefResolver;
import org.springframework.data.mongodb.core.convert.DefaultMongoTypeMapper;
import org.springframework.data.mapping.callback.EntityCallbacks;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.mapping.event.BeforeConvertCallback;

import java.util.Collections;
import java.util.concurrent.TimeUnit;

/**
 * MongoDB 配置：Spring Data MongoDB 3.x 已移除 AbstractMongoConfiguration，
 * 这里显式装配 MongoClient / MongoDatabaseFactory / MongoTemplate。
 */
@Getter
@Setter
@Configuration
public class MongoDBConfig {

    /**
     * 标准连接串，优先级高于 host/port/username/password；配置后库名也从 URI 路径解析。
     */
    @Value("${spring.data.mongodb.uri:}")
    private String uri;

    @Value("${spring.data.mongodb.database:}")
    private String database;

    @Value("${spring.data.mongodb.host:127.0.0.1}")
    private String host;

    @Value("${spring.data.mongodb.port:27017}")
    private Integer port;

    @Value("${spring.data.mongodb.username:}")
    private String username;

    @Value("${spring.data.mongodb.password:}")
    private String password;

    @Value("${spring.data.mongodb.connections-per-host:50}")
    private Integer mongoConnections;

    @Value("${spring.data.mongodb.connect-timeout:5000}")
    private Integer mongoConnectTimeout;

    @Value("${spring.data.mongodb.socket-timeout:30000}")
    private Integer mongoSocketTimeout;

    @Value("${spring.data.mongodb.max-wait-time:5000}")
    private Integer mongoMaxWaitTime;

    @Value("${spring.data.mongodb.max-idle-time:60000}")
    private Integer mongoMaxIdleTime;

    /**
     * 选择可用节点的超时（毫秒）：默认 30s 会让 /health 在 DB 故障时阻塞到超过容器健康检查预算，
     * 这里收敛到 3s，保证健康检查与业务接口快速失败。
     */
    @Value("${spring.data.mongodb.server-selection-timeout:3000}")
    private Integer mongoServerSelectionTimeout;

    @Bean
    public MongoTransactionManager transactionManager(MongoDatabaseFactory dbFactory) {
        return new MongoTransactionManager(dbFactory);
    }

    @Bean
    public WriteConcernResolver writeConcernResolver() {
        return action -> WriteConcern.MAJORITY;
    }

    @Bean
    public MongoClient mongoClient() {
        MongoClientSettings.Builder builder = MongoClientSettings.builder()
                //连接池上限：限制单机连接数，避免高负载下连接无限增长
                .applyToConnectionPoolSettings(pool -> pool
                        .maxSize(mongoConnections)
                        .maxWaitTime(mongoMaxWaitTime, TimeUnit.MILLISECONDS)
                        .maxConnectionIdleTime(mongoMaxIdleTime, TimeUnit.MILLISECONDS))
                //连接与读写超时：避免 DB 不可达时线程长期阻塞
                .applyToSocketSettings(socket -> socket
                        .connectTimeout(mongoConnectTimeout, TimeUnit.MILLISECONDS)
                        .readTimeout(mongoSocketTimeout, TimeUnit.MILLISECONDS))
                //节点选择超时：DB 不可达时快速失败，避免 /health 与业务接口被默认 30s 阻塞
                .applyToClusterSettings(cluster -> cluster
                        .serverSelectionTimeout(mongoServerSelectionTimeout, TimeUnit.MILLISECONDS))
                .writeConcern(WriteConcern.MAJORITY);

        //优先使用标准连接串：URI 内可携带多节点、副本集、认证库与连接参数
        if (StrUtil.isNotEmpty(uri)) {
            builder.applyConnectionString(new ConnectionString(uri));
            return MongoClients.create(builder.build());
        }
        //未配置 uri 时按 host/port/账号组装
        builder.applyToClusterSettings(cluster -> cluster.hosts(
                Collections.singletonList(new ServerAddress(host, port))));
        if (StrUtil.isNotEmpty(username)) {
            builder.credential(MongoCredential.createCredential(username, getDatabaseName(),
                    password == null ? new char[0] : password.toCharArray()));
        }
        return MongoClients.create(builder.build());
    }

    @Bean
    public MongoDatabaseFactory mongoDatabaseFactory(MongoClient mongoClient) {
        return new SimpleMongoClientDatabaseFactory(mongoClient, getDatabaseName());
    }

    @Bean
    public MongoMappingContext mongoMappingContext() {
        return new MongoMappingContext();
    }

    /**
     * 所有实体落库前统一生成 24 位字符串主键。
     * <p>
     * 不能依赖 Mongo 驱动生成：首次保存会写入 ObjectId 型的 {@code _id}，再次保存同一实体
     * 又会写入 String 型 {@code _id}，造成同 id 重复文档，且 {@code findById(String)} 查不到首次保存的任务。
     */
    @Bean
    public EntityCallbacks entityCallbacks() {
        BeforeConvertCallback<BaseEntity> idCallback = (entity, collection) -> {
            entity.ensureId();
            return entity;
        };
        return EntityCallbacks.create(idCallback);
    }

    @Bean
    public MappingMongoConverter mappingMongoConverter(MongoDatabaseFactory factory,
                                                        MongoMappingContext context,
                                                        BeanFactory beanFactory,
                                                        EntityCallbacks entityCallbacks) {
        DbRefResolver dbRefResolver = new DefaultDbRefResolver(factory);
        MappingMongoConverter mappingConverter = new MappingMongoConverter(dbRefResolver, context);
        try {
            mappingConverter.setCustomConversions(beanFactory.getBean(CustomConversions.class));
        } catch (NoSuchBeanDefinitionException ignore) {
            //使用默认转换器
        }
        //不把 _class 写入 Mongo
        mappingConverter.setTypeMapper(new DefaultMongoTypeMapper(null));
        mappingConverter.setEntityCallbacks(entityCallbacks);
        return mappingConverter;
    }

    @Bean
    public org.springframework.data.mongodb.core.MongoTemplate mongoTemplate(MongoDatabaseFactory dbFactory,
                                                                            MappingMongoConverter converter,
                                                                            EntityCallbacks entityCallbacks) {
        org.springframework.data.mongodb.core.MongoTemplate template =
                new org.springframework.data.mongodb.core.MongoTemplate(dbFactory, converter);
        template.setEntityCallbacks(entityCallbacks);
        template.setWriteConcernResolver(writeConcernResolver());
        return template;
    }

    /**
     * 库名优先取 URI 路径，其次取显式 database 配置。
     */
    public String getDatabaseName() {
        if (StrUtil.isNotEmpty(uri)) {
            String fromUri = new ConnectionString(uri).getDatabase();
            if (StrUtil.isNotEmpty(fromUri)) {
                return fromUri;
            }
        }
        if (StrUtil.isNotEmpty(database)) {
            return database;
        }
        throw new IllegalStateException("未配置 MongoDB 数据库名：请设置 spring.data.mongodb.uri 或 spring.data.mongodb.database");
    }
}
