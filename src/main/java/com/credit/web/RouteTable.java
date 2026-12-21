package com.credit.web;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 极小路由表：按段比较路径，提取 {name} 占位符，替代 Main 中的正则链。 */
public final class RouteTable {

    private final List<Route> routes;

    public RouteTable(List<Route> routes) {
        this.routes = List.copyOf(routes);
    }

    /** 命中并执行路由；返回 false 表示当前方法/路径没有注册。 */
    public boolean dispatch(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        for (var route : routes) {
            if (!route.method().equals(exchange.getRequestMethod())) continue;
            var params = match(route.template(), path);
            if (params == null) continue;
            route.handler().handle(exchange, params);
            return true;
        }
        return false;
    }

    public boolean hasPath(String path) {
        for (var route : routes) if (match(route.template(), path) != null) return true;
        return false;
    }

    /** 路径模板匹配：字面段必须相等，{name} 段接收任意非空片段。 */
    public static Map<String, String> match(String template, String path) {
        var expected = segments(template);
        var actual = segments(path);
        if (expected.size() != actual.size()) return null;
        var params = new HashMap<String, String>();
        for (int i = 0; i < expected.size(); i++) {
            String want = expected.get(i), got = actual.get(i);
            if (want.startsWith("{") && want.endsWith("}")) {
                String name = want.substring(1, want.length() - 1);
                if (name.isEmpty() || got.isEmpty()) return null;
                params.put(name, got);
            } else if (!want.equals(got)) return null;
        }
        return Map.copyOf(params);
    }

    private static List<String> segments(String path) {
        if (path == null || path.isEmpty() || path.charAt(0) != '/') return List.of();
        var parts = new java.util.ArrayList<String>();
        for (var part : path.substring(1).split("/", -1)) if (!part.isEmpty()) parts.add(part);
        return parts;
    }
}
