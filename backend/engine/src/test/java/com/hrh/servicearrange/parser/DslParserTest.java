package com.hrh.servicearrange.parser;

import com.hrh.servicearrange.entity.Inst;
import org.junit.Assert;
import org.junit.Test;

/**
 * 白盒测试：DSL 解析与图构建。
 */
public class DslParserTest {

    private final DslParser parser = new DslParser();

    @Test
    public void shouldBuildGraphForSimpleFlow() {
        Inst inst = parser.parser(simpleDsl());
        Assert.assertEquals(1, inst.getRoots().size());
        Assert.assertTrue(inst.getNodeMap().containsKey("start"));
        Assert.assertTrue(inst.getNodeMap().containsKey("end"));
        Assert.assertEquals(3, inst.getNodeMap().size());
        Assert.assertTrue(inst.getNodeChildsMap().get("start").contains("end"));
        Assert.assertTrue(inst.getNodeParentsMap().get("end").contains("start"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void shouldFailWhenStartMissing() {
        String dsl = "{\"cells\":[{\"id\":\"end\",\"cellType\":\"node_end\",\"data\":{}}],\"groups\":[]}";
        parser.parser(dsl);
    }

    @Test(expected = IllegalArgumentException.class)
    public void shouldFailWhenDslEmpty() {
        parser.parser("");
    }

    @Test
    public void shouldParseStartParamsTypeMap() {
        java.util.Map<String, String> types = DslParser.getDslStartParamsTypeMap(simpleDsl());
        Assert.assertEquals("string", types.get("echo"));
    }

    private String simpleDsl() {
        return "{\"cells\":["
                + "{\"id\":\"start\",\"name\":\"开始\",\"cellType\":\"node_start\",\"data\":{"
                + "\"inputsJsonSchema\":\"{\\\"type\\\":\\\"object\\\",\\\"properties\\\":{\\\"echo\\\":{\\\"type\\\":\\\"string\\\"}}}\",\"globals\":[]}},"
                + "{\"id\":\"e1\",\"cellType\":\"edge_common\",\"source\":{\"cell\":\"start\",\"port\":\"p1\"},\"target\":{\"cell\":\"end\",\"port\":\"p2\"}},"
                + "{\"id\":\"end\",\"name\":\"结束\",\"cellType\":\"node_end\",\"data\":{"
                + "\"contentType\":\"application/json\","
                + "\"outputsJsonSchema\":\"{\\\"type\\\":\\\"object\\\",\\\"properties\\\":{}}\"}}"
                + "],\"groups\":[]}";
    }
}
