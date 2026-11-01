package com.hrh.servicearrange.executor.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hrh.servicearrange.config.OrchestrationProperties;
import com.hrh.servicearrange.dao.InstLogDao;
import com.hrh.servicearrange.dao.TaskDao;
import com.hrh.servicearrange.entity.Inst;
import com.hrh.servicearrange.entity.InstLog;
import com.hrh.servicearrange.entity.Task;
import com.hrh.servicearrange.executor.ErrorClass;
import com.hrh.servicearrange.executor.Execute;
import com.hrh.servicearrange.parser.annotation.CellType;
import com.hrh.servicearrange.service.FlowRunGateway;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 子流程算子：把另一个流程当作当前流程的一个节点来执行（流程复用）。
 * <p>
 * 入参：
 * <pre>
 * {"planId":"子流程id","params":{...},"failOnChildFail":true,"sync":true}
 * </pre>
 * 出参：{@code {"subInstId":"...","state":"SUCCESS","outputs":{...}}}。
 * <p>
 * 嵌套深度记录在实例字段 {@code Inst.subflowDepth} 上，由父实例创建子实例时写入。
 * 不能用 ThreadLocal：子流程节点实际在另一个消费线程/另一个节点上执行，线程上下文传不过去，
 * 会导致 A→B→A 的循环调用完全不被拦截。深度超过 {@code task.orchestration.subflow-max-depth} 直接失败。
 */
@Service(CellType.FUN_SUBFLOW)
public class SubflowOperateExecutor implements Execute {

    @Autowired
    private FlowRunGateway flowRunGateway;
    @Autowired
    private OrchestrationProperties orchestration;

    @Override
    public Task runProcess(Task task, Inst inst, TaskDao taskDao, InstLogDao instLogDao) {
        int depth = inst == null || inst.getSubflowDepth() == null ? 0 : inst.getSubflowDepth();
        int maxDepth = orchestration == null ? 5 : orchestration.getSubflowMaxDepth();
        if (depth >= maxDepth) {
            task.setState(Task.STATE_FAIL);
            //循环调用属于配置错误，重试无意义
            task.setErrorClass(ErrorClass.FATAL.name());
            task.setErrorCode("SUBFLOW_DEPTH_EXCEEDED");
            task.setErrorMessage("子流程嵌套深度超过上限 " + maxDepth + "，可能存在循环调用");
            instLogDao.save(new InstLog(task.getInstId(), task.getPlanId(), task.getNodeId(), task.getId(),
                    InstLog.LEVEL_ERRO, "子流程嵌套深度超过上限 " + maxDepth + "，可能存在循环调用"));
            return task;
        }
        try {
            JSONObject inputs = JSONUtil.parseObj(task.getInputs() == null ? "{}" : task.getInputs());
            String subPlanId = inputs.getStr("planId", inputs.getStr("subPlanId"));
            if (StrUtil.isEmpty(subPlanId)) {
                task.setState(Task.STATE_FAIL);
                task.setErrorClass(ErrorClass.FATAL.name());
                task.setErrorCode("SUBFLOW_PLAN_MISSING");
                task.setErrorMessage("子流程节点需要 planId");
                instLogDao.save(new InstLog(task.getInstId(), task.getPlanId(), task.getNodeId(), task.getId(),
                        InstLog.LEVEL_ERRO, "子流程节点需要 planId"));
                return task;
            }
            JSONObject params = inputs.getJSONObject("params");
            if (params == null) {
                params = JSONUtil.createObj();
            }
            boolean failOnChildFail = inputs.getBool("failOnChildFail", true);
            boolean sync = inputs.getBool("sync", true);

            FlowRunGateway.ChildRun child = flowRunGateway.runChild(subPlanId, params, sync, depth + 1);

            JSONObject out = JSONUtil.createObj()
                    .set("subInstId", child.getInstId())
                    .set("state", child.getState());
            if (child.getOutputs() != null) {
                out.set("outputs", child.getOutputs());
            }
            if (child.getFailReason() != null) {
                out.set("failReason", child.getFailReason());
            }
            task.getOutputs().setContentType("application/json");
            task.getOutputs().setValue(JSONUtil.toJsonStr(out));
            //同步模式必须成功才算成功；异步模式子流程仍在 WAITE/RUNNING，不应判父节点失败
            boolean childOk = sync
                    ? Inst.STATE_SUCCESS.equals(child.getState())
                    : !Inst.STATE_FAIL.equals(child.getState()) && !Inst.STATE_CANCEL.equals(child.getState());
            task.setState(childOk || !failOnChildFail ? Task.STATE_SUCCESS : Task.STATE_FAIL);
            if (!childOk) {
                task.setErrorClass(ErrorClass.FATAL.name());
                task.setErrorCode("SUBFLOW_CHILD_FAIL");
                task.setErrorMessage("子流程状态为 " + child.getState());
            }
            instLogDao.save(new InstLog(task.getInstId(), task.getPlanId(), task.getNodeId(), task.getId(),
                    childOk ? InstLog.LEVEL_INFO : InstLog.LEVEL_WARN,
                    "子流程执行结束，subPlanId=" + subPlanId + "，subInstId=" + child.getInstId()
                            + "，state=" + child.getState()));
        } catch (Exception e) {
            task.setState(Task.STATE_FAIL);
            task.setErrorClass(ErrorClass.FATAL.name());
            task.setErrorCode("SUBFLOW_FAIL");
            task.setErrorMessage("子流程执行失败：" + e.getMessage());
            instLogDao.save(new InstLog(task.getInstId(), task.getPlanId(), task.getNodeId(), task.getId(),
                    InstLog.LEVEL_ERRO, "子流程执行失败：" + e.getMessage()));
        }
        return task;
    }
}
