package com.hrh.servicearrange;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration;
import org.springframework.boot.web.servlet.support.SpringBootServletInitializer;
import org.springframework.web.WebApplicationInitializer;

/**
 * @author huangrenhui
 * @date 2022/2/21
 * @flow
 */
/**
 * 排除 Spring Boot 的 Mongo 自动配置：MongoClient / MongoDatabaseFactory / MongoTemplate 全部由
 * {@code MongoDBConfig} 提供，避免 Boot 再绑定一次 MongoProperties（空密码会在绑定 char[] 时触发 NPE）。
 */
@SpringBootApplication(exclude = {MongoAutoConfiguration.class})
public class ServiceArrangeApplication extends SpringBootServletInitializer implements WebApplicationInitializer {
    public static void main(String[] args) {
        SpringApplication.run(ServiceArrangeApplication.class, args);
    }
}
