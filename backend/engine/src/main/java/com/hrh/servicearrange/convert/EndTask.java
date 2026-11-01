package com.hrh.servicearrange.convert;

import cn.hutool.json.JSONUtil;
import com.hrh.servicearrange.dsl.Cell;
import com.hrh.servicearrange.dsl.EndCell;
import com.hrh.servicearrange.entity.Inst;
import com.hrh.servicearrange.entity.Task;
import com.hrh.servicearrange.parser.annotation.TaskType;
import org.springframework.stereotype.Service;

/**
 * 结束节点
 */
@Service(TaskType.END)
public class EndTask implements TaskInterface {

    @Override
    public Task process(Cell cell, Inst inst, Task task) {
        EndCell tCell = JSONUtil.toBean(JSONUtil.parseObj(cell), EndCell.class);
        EndCell.Data data = tCell == null ? null : tCell.getData();
        //data 缺失时按「无输出配置」处理，避免后续 getContentType 等调用空指针
        if (data == null) {
            task.setInputs("{}");
            task.getOutputs().setContentType("application/json");
            task.getOutputs().setHeaderParams(inst.getHeaderParams());
            return task;
        }
        task.setInputs(JSONUtil.toJsonStr(data));
        task.getOutputs().setContentType(data.getContentType());
        task.getOutputs().setHeaderParams(inst.getHeaderParams());
        task.getOutputs().setJsonSchema(data.getOutputsJsonSchema());

        return task;
    }

}
