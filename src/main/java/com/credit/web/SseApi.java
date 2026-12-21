package com.credit.web;
import com.credit.support.Support;
import com.credit.job.JobService;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** SSE 事件流：历史回放与实时推送。 */
public final class SseApi {

    private SseApi() {}

    public static void history(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) { HttpResponses.notFound(exchange); return; }
        var events = job.trail.after(0);
        int cursor = events.isEmpty() ? 0 : ((Number) events.get(events.size() - 1).get("id")).intValue();
        HttpResponses.json(exchange, 200, Support.map("events",
                events.stream().filter(ReportViews::enabledEvent).toList(), "cursor", cursor));
    }

    public static void stream(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        if ("history=1".equals(exchange.getRequestURI().getRawQuery())) {
            history(ctx, exchange, params);
            return;
        }
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) { HttpResponses.notFound(exchange); return; }
        var afterStr = exchange.getRequestHeaders().getFirst("Last-Event-ID");
        if (afterStr == null || afterStr.isEmpty()) {
            afterStr = "0";
            var q = exchange.getRequestURI().getRawQuery();
            if (q != null) {
                for (var pair : q.split("&"))
                    if (pair.startsWith("after="))
                        afterStr = URLDecoder.decode(pair.substring(6), StandardCharsets.UTF_8);
            }
        }
        int after;
        try {
            after = Integer.parseInt(afterStr);
            if (after < 0) throw new NumberFormatException();
        } catch (Exception e) {
            HttpResponses.json(exchange, 400, Support.map("error", "事件序号无效"));
            return;
        }

        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(200, 0);
        var os = exchange.getResponseBody();
        try {
            while (true) {
                var events = job.trail.after(after);
                var terminal = JobService.TERMINAL.contains(job.status);
                for (var e : events) {
                    after = ((Number) e.get("id")).intValue();
                    if (!ReportViews.enabledEvent(e)) continue;
                    var line = "id: " + e.get("id") + "\ndata: " + Support.json(e) + "\n\n";
                    os.write(line.getBytes(StandardCharsets.UTF_8));
                    after = ((Number) e.get("id")).intValue();
                }
                os.write(": heartbeat\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
                if (terminal) break;
                if (events.isEmpty()) {
                    synchronized (job.trail) {
                        try {
                            job.trail.wait(5000);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }
        } finally {
            if (os != null) os.close();
        }
    }
}
