package com.hrh.servicearrange.vo;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ApiResponse {

    private ApiResponse() {
    }

    public static Map<String, Object> ok(Object data) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", 200);
        body.put("msg", "success");
        body.put("data", data);
        return body;
    }

    /**
     * 内存分页。page / size 任一为空时不分页，直接返回全量，保持旧调用方兼容。
     */
    public static Map<String, Object> page(List<?> all, Integer page, Integer size) {
        if (page == null || size == null) {
            return ok(all);
        }
        int p = Math.max(1, page);
        int s = Math.max(1, size);
        int total = all == null ? 0 : all.size();
        //用 long 计算偏移：超大 page 时 int 乘法会溢出成负数，导致 subList 越界
        long offset = ((long) p - 1) * s;
        int from = (int) Math.min(total, offset);
        int to = (int) Math.min(total, (long) from + s);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", all == null ? java.util.Collections.emptyList() : all.subList(from, to));
        data.put("total", total);
        data.put("page", p);
        data.put("size", s);
        data.put("pages", (total + s - 1) / s);
        return ok(data);
    }

    public static Map<String, Object> fail(int code, String msg) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("msg", msg);
        body.put("data", null);
        return body;
    }
}
