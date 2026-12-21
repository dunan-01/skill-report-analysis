package com.credit.web;
import com.credit.support.Support;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.util.Map;
import java.util.Set;

/** 静态页面与工作台入口。 */
public final class StaticApi {

    private StaticApi() {}

    public static void workbench(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        String jobId = params.get("jobId");
        // 保留请求中的任务 ID：即使任务不存在也不回退到别的调查。
        String page = Support.resource("index.html").replace("<body>",
                "<body class=\"task-workbench\" data-job-id=\"" + jobId + "\" data-loading-investigation=\"true\">");
        HttpResponses.send(exchange, 200, page, "text/html");
    }

    public static void asset(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.startsWith("/js/")) {
            String module = params.getOrDefault("name", path.substring(4));
            if (!Set.of("state.js", "api.js", "progress.js", "library.js", "review.js", "execution.js").contains(module)) {
                HttpResponses.notFound(exchange);
                return;
            }
            HttpResponses.send(exchange, 200, Support.resource("js/" + module), "text/javascript");
            return;
        }
        String name = "/".equals(path) ? "index.html" : path.substring(1);
        if (!Set.of("index.html", "app.js", "app.css", "qa.js").contains(name)) {
            HttpResponses.notFound(exchange);
            return;
        }
        String contentType = name.endsWith("js") ? "text/javascript"
                : name.endsWith("css") ? "text/css" : "text/html";
        HttpResponses.send(exchange, 200, Support.resource(name), contentType);
    }
}
