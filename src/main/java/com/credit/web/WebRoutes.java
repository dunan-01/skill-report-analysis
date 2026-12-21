package com.credit.web;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 显式路由表：按资源分组，路径模板可读，不再使用正则链分发。 */
public final class WebRoutes {

    private WebRoutes() {}

    private static Map<String, String> withAction(Map<String, String> params, String action) {
        var result = new HashMap<>(params);
        result.put("action", action);
        return result;
    }

    public static RouteTable build(WebContext ctx) {
        return new RouteTable(List.of(
            // 调查任务
            new Route("POST", "/api/jobs", (e, p) -> JobApi.create(ctx, e, p)),
            new Route("POST", "/api/jobs/{jobId}/resume", (e, p) -> JobApi.action(ctx, e, withAction(p, "resume"))),
            new Route("POST", "/api/jobs/{jobId}/cancel", (e, p) -> JobApi.action(ctx, e, withAction(p, "cancel"))),
            new Route("GET", "/api/jobs/{jobId}", (e, p) -> JobApi.status(ctx, e, p)),
            new Route("GET", "/api/jobs/{jobId}/audit", (e, p) -> JobApi.audit(ctx, e, p)),

            // 实时进度
            new Route("GET", "/api/jobs/{jobId}/events", (e, p) -> SseApi.stream(ctx, e, p)),

            // 报告与 PDF
            new Route("GET", "/api/jobs/{jobId}/reports/{key}/view", (e, p) -> ReportApi.reportView(ctx, e, p)),
            new Route("GET", "/api/jobs/{jobId}/reports/{key}", (e, p) -> ReportApi.report(ctx, e, p)),
            new Route("GET", "/api/jobs/{jobId}/pdf/{key}", (e, p) -> ReportApi.pdf(ctx, e, p)),

            // 问答
            new Route("POST", "/api/jobs/{jobId}/qa", (e, p) -> QaApi.ask(ctx, e, p)),
            new Route("GET", "/api/jobs/{jobId}/qa/context", (e, p) -> QaApi.context(ctx, e, p)),
            new Route("GET", "/api/jobs/{jobId}/qa/sources/{sourceId}", (e, p) -> QaApi.source(ctx, e, p)),

            // 项目资料库
            new Route("POST", "/api/library/fields", (e, p) -> LibraryApi.fields(ctx, e, p)),
            new Route("GET", "/api/library", (e, p) -> LibraryApi.snapshot(ctx, e, p)),

            // 页面与静态资源
            new Route("GET", "/workbench/{jobId}", (e, p) -> StaticApi.workbench(ctx, e, p)),
            new Route("GET", "/", (e, p) -> StaticApi.asset(ctx, e, p)),
            new Route("GET", "/app.js", (e, p) -> StaticApi.asset(ctx, e, p)),
            new Route("GET", "/app.css", (e, p) -> StaticApi.asset(ctx, e, p)),
            new Route("GET", "/qa.js", (e, p) -> StaticApi.asset(ctx, e, p)),
            new Route("GET", "/js/{name}", (e, p) -> StaticApi.asset(ctx, e, p))
        ));
    }
}
