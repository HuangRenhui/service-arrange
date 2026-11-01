package com.hrh.servicearrange.service;

import cn.hutool.json.JSONObject;

/**
 * 流程触发网关。
 * <p>
 * engine 模块在子流程算子中需要拉起另一个实例，但实例运行服务位于接入层（web），
 * 这里用接口把依赖反向，避免 engine 直接依赖 web。
 */
public interface FlowRunGateway {

    /**
     * 拉起子流程并等待结果。
     *
     * @param planId 子流程 id
     * @param params 开始节点入参
     * @param sync   是否同步等待执行结果
     * @param depth  子实例的嵌套深度（父实例深度 + 1），落库到子实例上，跨线程也能校验
     */
    ChildRun runChild(String planId, JSONObject params, boolean sync, int depth);

    /**
     * 子流程运行结果。
     */
    class ChildRun {
        private String instId;
        private String state;
        private Object outputs;
        private String failReason;

        public String getInstId() {
            return instId;
        }

        public void setInstId(String instId) {
            this.instId = instId;
        }

        public String getState() {
            return state;
        }

        public void setState(String state) {
            this.state = state;
        }

        public Object getOutputs() {
            return outputs;
        }

        public void setOutputs(Object outputs) {
            this.outputs = outputs;
        }

        public String getFailReason() {
            return failReason;
        }

        public void setFailReason(String failReason) {
            this.failReason = failReason;
        }
    }
}
