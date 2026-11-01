package com.hrh.servicearrange.service;

import cn.hutool.json.JSONObject;
import com.hrh.servicearrange.config.OrchestrationProperties;
import com.hrh.servicearrange.dao.InstDao;
import com.hrh.servicearrange.entity.Inst;
import com.hrh.servicearrange.vo.InstRunParamsVo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.HashMap;

/**
 * 流程触发网关实现：委托给实例运行服务。
 * <p>
 * 同步模式必须等待子流程进入终态：子实例创建后立即返回的只是 WAITE，
 * 直接把它当作结果会让父节点在子流程真正执行完之前就继续，输出为空且失败状态无法感知。
 */
@Service
public class FlowRunGatewayImpl implements FlowRunGateway {

    @Autowired
    private InstRunService instRunService;
    @Autowired
    private InstDao instDao;
    @Autowired
    private OrchestrationProperties orchestration;

    @Override
    public ChildRun runChild(String planId, JSONObject params, boolean sync, int depth) {
        InstRunParamsVo paramsVo = new InstRunParamsVo();
        paramsVo.setOptType("run");
        paramsVo.setSync(sync);
        InstRunService.RunResult result = instRunService.run(planId, paramsVo, params, null,
                new HashMap<>(), null, depth);
        Inst inst = result.getInst();
        if (sync) {
            return waitChild(inst);
        }
        return toChild(inst);
    }

    /**
     * 轮询子实例直到终态；超过编排任务超时时间按 TIMEOUT 返回，由父节点按失败策略处理。
     */
    private ChildRun waitChild(Inst created) {
        long timeoutMs = orchestration == null ? 60000L : Math.max(1000L, orchestration.getTaskTimeoutMs());
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Inst current = instDao.findById(created.getId()).orElse(null);
            if (current == null) {
                ChildRun child = toChild(created);
                child.setState(Inst.STATE_FAIL);
                child.setFailReason("子流程实例已被删除：" + created.getId());
                return child;
            }
            if (isTerminal(current.getState())) {
                return toChild(current);
            }
            try {
                Thread.sleep(200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                ChildRun child = toChild(current);
                child.setState(Inst.STATE_FAIL);
                child.setFailReason("等待子流程时线程被中断");
                return child;
            }
        }
        Inst current = instDao.findById(created.getId()).orElse(created);
        ChildRun child = toChild(current);
        child.setState("TIMEOUT");
        child.setFailReason("子流程执行超时（" + timeoutMs + "ms），subInstId=" + created.getId());
        return child;
    }

    private boolean isTerminal(String state) {
        return Inst.STATE_SUCCESS.equals(state) || Inst.STATE_FAIL.equals(state) || Inst.STATE_CANCEL.equals(state);
    }

    private ChildRun toChild(Inst inst) {
        ChildRun child = new ChildRun();
        child.setInstId(inst.getId());
        child.setState(inst.getState());
        child.setOutputs(inst.getOutputs());
        child.setFailReason(inst.getFailReason());
        return child;
    }
}
