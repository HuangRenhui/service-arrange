package com.hrh.servicearrange.mq;

import org.springframework.stereotype.Component;

import java.util.concurrent.locks.ReentrantLock;

/**
 * 进程内实例锁。
 * <p>
 * 作用：在 MQ 消费线程与本地直连分片线程之间保证「同一实例同一时刻只有一个推进者」，
 * 覆盖 MQ ↔ 本地切换的瞬间（此时既可能有 MQ 消息在途，也可能有本地任务在队列里）。
 * <p>
 * 跨节点串行仍由 MQ 模式下的 ZooKeeper 锁负责；本锁只解决单进程内并发。
 */
@Component
public class InstanceLock {

    /**
     * 固定数量的锁槽（分段锁）：实例 id 按哈希固定落到某一槽，避免按实例数无限累积锁对象。
     * 极少数不同实例落到同一槽时只会短暂排队，不影响正确性。
     */
    private static final int STRIPES = 1024;

    private final ReentrantLock[] locks = new ReentrantLock[STRIPES];

    public InstanceLock() {
        for (int i = 0; i < STRIPES; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    /**
     * 取实例对应的锁槽。
     */
    public ReentrantLock lockOf(String instId) {
        int hash = instId == null ? 0 : instId.hashCode();
        return locks[Math.floorMod(hash, STRIPES)];
    }
}
