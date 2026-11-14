package com.hrh.servicearrange.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        log.warn("请求参数错误：{}", e.getMessage());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", 400);
        body.put("msg", e.getMessage());
        body.put("data", null);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> fallback(Exception e) {
        //必须落日志：未捕获异常如果只回写响应体，排障时没有任何堆栈可查
        log.error("接口处理异常", e);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", 500);
        //对外只给通用提示，内部异常信息（SQL、路径、连接串等）写入日志，避免泄露
        body.put("msg", "服务内部错误，请稍后重试（可凭响应头 traceId 排查服务端日志）");
        body.put("data", null);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }
}
