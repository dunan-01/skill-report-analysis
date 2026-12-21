package com.credit.web;
import com.credit.support.Support;
import com.credit.library.LibraryStore;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

/** 项目资料库：登记任务展示字段与读取归档索引。 */
public final class LibraryApi {

    private LibraryApi() {}

    public static void fields(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        String type = Objects.toString(exchange.getRequestHeaders().getFirst("Content-Type"), "")
                .split(";")[0].strip();
        if (!"application/json".equals(type)) {
            HttpResponses.json(exchange, 415, Support.map("error", "请使用 JSON 提交资料库字段。"));
            return;
        }
        byte[] raw = exchange.getRequestBody().readNBytes(16385);
        if (raw.length == 0 || raw.length > 16384) {
            HttpResponses.json(exchange, raw.length == 0 ? 400 : 413,
                    Support.map("error", "资料库字段为空或超过16KB限制。"));
            return;
        }
        try {
            var payload = Support.obj(Support.parse(new String(raw, StandardCharsets.UTF_8)));
            String jobId = Support.str(payload.get("job_id"));
            if (!ctx.service.jobs.containsKey(jobId)) {
                HttpResponses.json(exchange, 404, Support.map("error", "调查不存在，无法登记资料库字段。"));
                return;
            }
            ctx.service.libraryStore.recordFields(jobId, LibraryStore.parseFields(payload.get("fields")));
            HttpResponses.json(exchange, 200, Support.map("ok", true, "job_id", jobId));
        } catch (IllegalArgumentException bad) {
            HttpResponses.json(exchange, 400, Support.map("error", bad.getMessage()));
        }
    }

    public static void snapshot(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        HttpResponses.json(exchange, 200, ctx.service.libraryStore.snapshot());
    }
}
