package com.hrh.servicearrange.mq;

import com.hrh.servicearrange.config.BackpressureProperties;
import com.hrh.servicearrange.dao.TaskDao;
import com.hrh.servicearrange.entity.Task;
import com.hrh.servicearrange.executor.ErrorClass;
import com.hrh.servicearrange.executor.Execute;
import com.hrh.servicearrange.parser.CellTypeMapper;
import com.hrh.servicearrange.utils.SpringBeanUtils;
import com.hrh.servicearrange.vo.Task4MQ;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 任务执行入口：执行具体任务。
 * <p>
 * 不再直接绑定 MQ 通道——MQ 监听在 {@link MqTaskRunListener}（仅在 mq / auto 模式装配），
 * 本地直连由 {@link TaskDispatcher} 调用 {@link #runLocal(Task4MQ)}。
 */
@Slf4j
@Component
public class TaskRunConsumer {

    @Autowired
    private TaskDao taskDao;
    @Autowired
    private TaskProductor taskProductor;
    @Autowired
    private BackpressureProperties backpressure;

    /**
     * 本地直连入口：不经过 MQ，没有 channel / deliveryTag。
     * <p>
     * ack / nack 内部已判空 channel，因此传 null 安全；本地模式不做 MQ 重投，
     * 失败重试由 {@code Task.RetryRules} / {@code runNackTimes} 与结果推进逻辑控制。
     */
    public void runLocal(Task4MQ task4MQ) {
        run(task4MQ, null, null);
    }

    public void run(Task4MQ task4MQ, Channel channel, Long deliveryTag) {
        Task task = null;
        try {
            task = taskDao.findById(task4MQ.getId()).orElse(null);
            if (task == null) {
                taskProductor.ackTask(deliveryTag, channel, "ack,can't find the task:" + task4MQ.getId());
                return;
            }
            //超过重试上限，强制 ack 丢弃，避免毒消息永久占用消费线程（当前消费并发为 1，占用即阻塞整条链路）
            int runNackTimes = task.getRunNackTimes() == null ? 0 : task.getRunNackTimes();
            if (runNackTimes >= backpressure.getMaxHandleTimes()) {
                //超过上限不能再静默 ack：标记任务失败并产出失败结果，避免实例永久停在运行中
                task.setState(Task.STATE_FAIL);
                task.setErrorClass(ErrorClass.FATAL.name());
                task.setErrorCode("RUN_ABANDONED");
                task.setErrorMessage("任务执行次数达到上限 " + backpressure.getMaxHandleTimes() + "，已放弃");
                taskDao.save(task);
                try {
                    taskProductor.sendTaskResult(task);
                } catch (Exception sendError) {
                    log.error("放弃任务后回传失败结果异常, taskId={}", task.getId(), sendError);
                }
                taskProductor.ackTask(deliveryTag, channel, "ack,runNackTimes>=" + backpressure.getMaxHandleTimes() + ",abandon and ack.");
                return;
            }
            Execute execute = (Execute) SpringBeanUtils.getBeanOrNull(CellTypeMapper.resolveExecuteType(task));
            if (execute != null) {
                execute.run(task.getId());
                taskProductor.ackTask(deliveryTag, channel, "success run");
            } else {
                handleFailure(task, channel, deliveryTag,
                        "未找到类型 " + task.getType() + " 的执行器", null);
            }
        } catch (Exception e) {
            log.error("run task fail, taskId={}", task4MQ.getId(), e);
            if (task != null) {
                handleFailure(task, channel, deliveryTag, "任务执行异常", e);
            } else {
                taskProductor.ackTask(deliveryTag, channel, "Exception with missing task, do ack.");
            }
        }
    }

    /**
     * 执行失败统一处理：累计次数后重投；超过上限标记任务失败并产出失败结果，让实例正常结束。
     * <p>
     * 本地直连没有 MQ 通道，不能依赖 nack，必须重新入本地队列，否则任务会永久卡在 WAITE。
     */
    private void handleFailure(Task task, Channel channel, Long deliveryTag, String reason, Exception e) {
        int times = task.getRunNackTimes() == null ? 0 : task.getRunNackTimes();
        int next = times + 1;
        task.setRunNackTimes(next);
        if (next >= backpressure.getMaxHandleTimes()) {
            task.setState(Task.STATE_FAIL);
            //标记 FATAL，避免结果推进时再按 RetryRules 重试，形成无限循环
            task.setErrorClass(ErrorClass.FATAL.name());
            task.setErrorCode("RUN_ABANDONED");
            task.setErrorMessage(reason + "，已执行 " + next + " 次仍未成功");
            taskDao.save(task);
            //放弃阶段的投递不能再抛回外层 catch：否则会再次进入 handleFailure，
            //次数继续累加并重复放弃，形成放大循环
            try {
                taskProductor.sendTaskResult(task);
            } catch (Exception sendError) {
                log.error("放弃任务后回传失败结果异常, taskId={}", task.getId(), sendError);
            }
            //必须 ack：否则 RUN 消息未确认会在连接恢复后重投，导致失败结果重复推进实例
            taskProductor.ackTask(deliveryTag, channel,
                    "ack,runNackTimes>=" + next + ",abandon after send fail result.");
            return;
        }
        taskDao.save(task);
        if (channel != null) {
            taskProductor.nAckTask(deliveryTag, channel, reason);
        } else {
            //本地直连重投必须只走本地队列：走 sendTaskRun 会在 MQ 恢复后把消息投到 MQ，
            //而当前链路的消费端在本地队列，消息就此丢失
            taskProductor.sendTaskRunLocal(task);
        }
    }
}
