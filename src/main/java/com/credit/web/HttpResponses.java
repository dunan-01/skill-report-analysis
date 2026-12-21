package com.credit.web;
import com.credit.support.Support;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** HTTP 响应统一出口：UTF-8、禁缓存、防 MIME 嗅探。 */
public final class HttpResponses {

    private HttpResponses() {}

    public static void send(HttpExchange exchange, int code, String body, String contentType) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType + "; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(code, bytes.length);
        var os = exchange.getResponseBody();
        try {
            os.write(bytes);
        } finally {
            if (os != null) os.close();
        }
    }

    public static void json(HttpExchange exchange, int code, Object data) throws IOException {
        send(exchange, code, Support.json(data), "application/json");
    }

    public static void error(HttpExchange exchange, int code, String message) throws IOException {
        json(exchange, code, Support.map("error", message));
    }

    public static void notFound(HttpExchange exchange) throws IOException {
        error(exchange, 404, "任务或文件不存在，请核对工作台地址及服务使用的调查输出目录。");
    }

    public static void methodNotAllowed(HttpExchange exchange) throws IOException {
        error(exchange, 405, "请求方法不支持");
    }

    public static void internalError(HttpExchange exchange) throws IOException {
        error(exchange, 500, "服务处理失败，请查看终端。");
    }
}
