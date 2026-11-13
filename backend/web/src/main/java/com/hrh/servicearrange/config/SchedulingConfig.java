package com.hrh.servicearrange.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 开启 Spring 定时任务，供流程 cron 触发使用。
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
