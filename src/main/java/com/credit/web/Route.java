package com.credit.web;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.util.Map;

/** 一条显式 HTTP 路由。template 使用 /api/jobs/{jobId} 形式的占位符，不使用正则匹配路径。 */
record Route(String method, String template, RouteHandler handler) {}

@FunctionalInterface
interface RouteHandler {
    public void handle(HttpExchange exchange, Map<String, String> params) throws IOException;
}
