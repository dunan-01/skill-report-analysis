package com.credit.web;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.report.Reports;
import com.credit.report.ReportLimitations;
import com.credit.report.PdfReports;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/** 报告资源：Markdown/HTML 正文与 PDF 导出。 */
public final class ReportApi {

    private ReportApi() {}

    public static void report(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) { HttpResponses.notFound(exchange); return; }
        String name = params.get("key");
        var path = reportPath(job, name);
        if (path == null) { HttpResponses.notFound(exchange); return; }
        var content = Files.readString(path);
        if (!name.equals("html")) content=ReportLimitations.historical(content);
        if ("partial".equals(job.status)) content = "【未正式交付，仅供人工复核】\n\n" + content;
        if (name.equals("html")) content = Reports.compactInvestigationView(ReportViews.currentReportView(job, content));
        HttpResponses.send(exchange, 200, content, "html".equals(name) ? "text/html" : "text/plain");
    }

    /** 单技能报告的 HTML 视图，供报告阶段在 iframe 中直接阅读。 */
    public static void reportView(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) { HttpResponses.notFound(exchange); return; }
        String name = params.get("key");
        var path = reportPath(job, name);
        if (path == null) { HttpResponses.notFound(exchange); return; }
        var content = Files.readString(path);
        if (!name.equals("html")) content=ReportLimitations.historical(content);
        if ("partial".equals(job.status)) content = "【未正式交付，仅供人工复核】\n\n" + content;
        var html = name.equals("html")
                ? Reports.compactInvestigationView(ReportViews.currentReportView(job, content))
                : Reports.renderSingleSkill(name, content, job.r);
        HttpResponses.send(exchange, 200, html, "text/html");
    }

    /** 运行中只放行已完成的单技能报告；合并 HTML 仍只在正式交付后可用。 */
    static Path reportPath(Job job, String name) {
        if (name == null) return null;
        boolean delivered = Set.of("succeeded", "limited").contains(job.status);
        boolean draft = "partial".equals(job.status);
        boolean merged = name.equals("html");
        boolean skill = Support.NODES.stream().anyMatch(n -> n.key().equals(name));
        boolean live = skill && job.trail.liveReport(name) != null;
        if (merged) {
            if (!delivered) return null;
        } else if (!skill || !(delivered || draft || live)) {
            return null;
        }
        var artifacts = job.artifacts == null ? Map.<String, Path>of() : job.artifacts;
        var path = artifacts.get(name);
        if (path == null && !merged) path = job.trail.liveReport(name);
        if (path == null || !Files.isRegularFile(path)) return null;
        return path;
    }

    public static void pdf(WebContext ctx, HttpExchange exchange, Map<String, String> params) throws IOException {
        var job = ctx.service.find(params.get("jobId"));
        if (job == null) { HttpResponses.notFound(exchange); return; }
        String key = params.get("key");
        if (!Set.of("succeeded", "limited").contains(job.status)) {
            HttpResponses.json(exchange, 409, Support.map("error", "调查报告尚未成功生成，暂不能下载 PDF。"));
            return;
        }
        if (!key.equals("all") && Support.NODES.stream().noneMatch(n -> n.key().equals(key))) {
            HttpResponses.json(exchange, 404, Support.map("error", "报告不存在。"));
            return;
        }
        if (!ctx.pdfSlots.tryAcquire()) {
            HttpResponses.json(exchange, 429, Support.map("error", "PDF 正在导出，请稍后重试。"));
            return;
        }
        try {
            var reports = new java.util.LinkedHashMap<String, String>();
            for (var node : Support.NODES)
                if (job.artifacts.containsKey(node.key()) && (key.equals("all") || node.key().equals(key)))
                    reports.put(node.key(), ReportLimitations.historical(Files.readString(job.artifacts.get(node.key()))));
            byte[] pdf = PdfReports.render(job.r, reports);
            String label = key.equals("all")
                    ? "合并尽调报告"
                    : Support.NODES.stream().filter(n -> n.key().equals(key)).findFirst().orElseThrow().label();
            String filename = java.net.URLEncoder.encode(job.r.name() + "-" + label + ".pdf", StandardCharsets.UTF_8)
                    .replace("+", "%20");
            exchange.getResponseHeaders().set("Content-Type", "application/pdf");
            exchange.getResponseHeaders().set("Content-Disposition",
                    "attachment; filename=\"report-" + key + ".pdf\"; filename*=UTF-8''" + filename);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.sendResponseHeaders(200, pdf.length);
            try (var output = exchange.getResponseBody()) { output.write(pdf); }
        } finally {
            ctx.pdfSlots.release();
        }
    }
}
