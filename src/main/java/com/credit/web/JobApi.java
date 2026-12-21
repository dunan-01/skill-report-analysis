package com.credit.web;
import com.credit.support.Support;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 调查任务资源：创建、状态、审计、取消与续跑。 */
public final class JobApi {

    private JobApi() {}

    public static void create(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        String type = Objects.toString(exchange.getRequestHeaders().getFirst("Content-Type"), "")
                .split(";")[0].strip();
        if (!"application/json".equals(type)) {
            HttpResponses.json(exchange, 415, Support.map("error", "请使用 JSON 提交调查参数。"));
            return;
        }
        byte[] raw = exchange.getRequestBody().readNBytes(16385);
        if (raw.length == 0 || raw.length > 16384) {
            HttpResponses.json(exchange, raw.length == 0 ? 400 : 413,
                    Support.map("error", "调查参数为空或超过16KB限制。"));
            return;
        }
        Support.Request r;
        String requestId;
        try {
            var body = Support.parse(new String(raw, StandardCharsets.UTF_8));
            if (!(body instanceof Map)) throw new IllegalArgumentException();
            var values = new java.util.LinkedHashMap<>(Support.obj(body));
            Object businessId = values.remove("request_id");
            String headerId = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            if (businessId != null && !(businessId instanceof String)) throw new IllegalArgumentException();
            requestId = businessId == null ? (headerId == null ? "" : headerId) : (String) businessId;
            if (headerId != null && !headerId.equals(requestId)) throw new IllegalArgumentException();
            if (!requestId.isEmpty() && !requestId.matches("[A-Za-z0-9_.:-]{1,128}"))
                throw new IllegalArgumentException();
            if (values.containsKey("mode") && !"agentscope".equals(values.get("mode"))) {
                HttpResponses.json(exchange, 400, Support.map("error", "调查仅支持 agentscope 模式，可省略 mode。"));
                return;
            }
            r = Support.Request.validate(values);
        } catch (Exception e) {
            HttpResponses.json(exchange, 400, Support.map("error",
                    "参数无效，请检查企业 ID、四位报告年度、调查场景、操作人、interface_params 的字段及类型，以及 request_id（1—128位字母、数字、_.:-）。"));
            return;
        }
        try {
            ctx.baseUrl(exchange); // 建任务前先校验对外地址配置，避免生成不可用链接。
            var submission = ctx.service.submit(r, requestId);
            var response = ctx.service.submissionResponse(exchange, submission);
            exchange.getResponseHeaders().set("Location", (String) response.get("status_url"));
            HttpResponses.json(exchange, submission.reused() ? 200 : 202, response);
        } catch (IllegalStateException | IllegalArgumentException e) {
            HttpResponses.json(exchange, 409, Support.map("error", e.getMessage()));
        }
    }

    public static void status(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) { HttpResponses.notFound(exchange); return; }
        HttpResponses.json(exchange, 200, ctx.service.snapshot(job));
    }

    public static void audit(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) { HttpResponses.notFound(exchange); return; }
        HttpResponses.json(exchange, 200, Support.map(
                "task_id", job.id,
                "records", job.trail.after(0).stream().map(e -> e.get("audit")).toList()));
    }

    public static void action(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) {
            HttpResponses.json(exchange, 404, Support.map("error", "调查不存在"));
            return;
        }
        String type = Objects.toString(exchange.getRequestHeaders().getFirst("Content-Type"), "")
                .split(";")[0].strip();
        if (!"application/json".equals(type)) {
            HttpResponses.json(exchange, 415, Support.map("error", "请使用 JSON"));
            return;
        }
        try {
            byte[] bytes = exchange.getRequestBody().readNBytes(1025);
            if (bytes.length > 1024) throw new IllegalArgumentException();
            var body = Support.parse(new String(bytes, StandardCharsets.UTF_8));
            if (!(body instanceof Map<?, ?> values) || !Set.of("agent", "step").containsAll(values.keySet()))
                throw new IllegalArgumentException();
            ctx.baseUrl(exchange);
            if ("cancel".equals(params.get("action"))) {
                ctx.service.cancel(job);
                HttpResponses.json(exchange, 202, Support.map("id", job.id));
            } else {
                var submission = ctx.service.resume(job,
                        Support.str(values.get("agent")), Support.str(values.get("step")));
                HttpResponses.json(exchange, 202, ctx.service.submissionResponse(exchange, submission));
            }
        } catch (IllegalStateException busy) {
            HttpResponses.json(exchange, 409, Support.map("error", busy.getMessage()));
        } catch (RuntimeException invalid) {
            HttpResponses.json(exchange, 400, Support.map("error", "请核对任务、智能体和步骤"));
        }
    }
}
