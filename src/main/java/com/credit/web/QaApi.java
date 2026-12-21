package com.credit.web;
import com.credit.support.Support;
import com.credit.library.InvestigationQa;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

/** 调查问答资源：提问、上下文与出处。 */
public final class QaApi {

    private QaApi() {}

    public static void ask(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) {
            HttpResponses.json(exchange, 404, Support.map("error", "调查不存在，请重新打开当前调查。"));
            return;
        }
        String type = Objects.toString(exchange.getRequestHeaders().getFirst("Content-Type"), "")
                .split(";")[0].strip();
        if (!"application/json".equals(type)) {
            HttpResponses.json(exchange, 415, Support.map("error", "请使用 JSON 提交问题。"));
            return;
        }
        byte[] body = exchange.getRequestBody().readNBytes(65537);
        if (body.length > 65536) {
            HttpResponses.json(exchange, 413, Support.map("error", "问题及上下文过长。"));
            return;
        }
        InvestigationQa.Question question;
        try {
            question = InvestigationQa.Question.parse(Support.parse(new String(body, StandardCharsets.UTF_8)));
        } catch (Exception invalid) {
            HttpResponses.json(exchange, 400,
                    Support.map("error", "问题格式无效，问题须为1—2000字，上下文最多6条。"));
            return;
        }
        if (!ctx.qaSlots.tryAcquire()) {
            HttpResponses.json(exchange, 429, Support.map("error", "问答请求较多，请稍后重试。"));
            return;
        }
        try {
            HttpResponses.json(exchange, 200,
                    job.qa.answer(question, job.status, job.artifacts, ctx.service.env));
        } catch (IllegalStateException busy) {
            HttpResponses.json(exchange, 409, Support.map("error", busy.getMessage()));
        } finally {
            ctx.qaSlots.release();
        }
    }

    public static void context(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) { HttpResponses.notFound(exchange); return; }
        HttpResponses.json(exchange, 200, job.qa.context(job.status, job.artifacts));
    }

    public static void source(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) { HttpResponses.notFound(exchange); return; }
        var source = job.qa.source(params.get("sourceId"), job.status, job.artifacts);
        if (source != null) {
            HttpResponses.send(exchange, 200, source.label() + "\n\n" + source.text(), "text/plain");
            return;
        }
        HttpResponses.json(exchange, 404, Support.map("error", "当前调查中没有此出处。"));
    }
}
