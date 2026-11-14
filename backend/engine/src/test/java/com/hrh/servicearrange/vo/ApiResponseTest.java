package com.hrh.servicearrange.vo;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 统一返回与内存分页契约。
 */
public class ApiResponseTest {

    @Test
    public void pageShouldSliceAndReportTotal() {
        List<String> all = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            all.add("n" + i);
        }
        Map<String, Object> body = ApiResponse.page(all, 2, 10);
        Assert.assertEquals(200, body.get("code"));
        Map<?, ?> data = (Map<?, ?>) body.get("data");
        Assert.assertEquals(25, data.get("total"));
        Assert.assertEquals(2, data.get("page"));
        Assert.assertEquals(10, data.get("size"));
        Assert.assertEquals(3, data.get("pages"));
        Assert.assertEquals(10, ((List<?>) data.get("list")).size());
        Assert.assertEquals("n10", ((List<?>) data.get("list")).get(0));
    }

    @Test
    public void pageShouldReturnAllWhenPagingParamsAbsent() {
        List<String> all = new ArrayList<>();
        all.add("a");
        all.add("b");
        Map<String, Object> body = ApiResponse.page(all, null, null);
        Assert.assertTrue(body.get("data") instanceof List);
        Assert.assertEquals(2, ((List<?>) body.get("data")).size());
    }

    @Test
    public void pageShouldClampOutOfRangePage() {
        List<String> all = new ArrayList<>();
        all.add("a");
        Map<String, Object> body = ApiResponse.page(all, 99, 10);
        Map<?, ?> data = (Map<?, ?>) body.get("data");
        Assert.assertEquals(0, ((List<?>) data.get("list")).size());
        Assert.assertEquals(1, data.get("total"));
    }
}
