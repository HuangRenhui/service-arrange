package com.hrh.servicearrange.config;

import org.apache.curator.RetryPolicy;
import org.apache.curator.framework.CuratorFramework;
import org.apache.curator.framework.CuratorFrameworkFactory;
import org.apache.curator.retry.ExponentialBackoffRetry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;
//  https://blog.51cto.com/u_15239532/2859508#__guaranteed_253
//  https://blog.csdn.net/u013938578/article/details/104154829
@ConfigurationProperties(prefix = "zk")
@Component("zookeeperConfig")
@ConditionalOnProperty(prefix = "zk", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ZookeeperConfig {

    /**
     * 是否启用 ZooKeeper 客户端：local 单机联调置 false，避免无 ZK 时后台线程无限重连刷日志。
     */
    private boolean enabled = true;

    @Value("${zk.url:127.0.0.1:2181}")
    private String zkUrl;

    /**
     * 会话超时（毫秒）：过短会在网络抖动时频繁重连并丢失临时节点，需与 ZK 服务端 tickTime 匹配。
     */
    @Value("${zk.session-timeout:60000}")
    private int sessionTimeoutMs;

    /**
     * 建连超时（毫秒）：避免启动或锁操作长时间阻塞在连接阶段。
     */
    @Value("${zk.connection-timeout:15000}")
    private int connectionTimeoutMs;

    @Bean
    public CuratorFramework getCuratorFramework() {
        RetryPolicy retryPolicy = new ExponentialBackoffRetry(1000, 3);
        CuratorFramework client = CuratorFrameworkFactory.builder()
                .connectString(zkUrl)
                .sessionTimeoutMs(sessionTimeoutMs)
                .connectionTimeoutMs(connectionTimeoutMs)
                .retryPolicy(retryPolicy)
                .build();
        client.start();
        return client;
    }
}
