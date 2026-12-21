package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;

import java.nio.file.Files;
import java.util.Map;

import static com.credit.support.Support.map;

/** 运行中单技能报告：完成即写盘、快照可见、HTML 可预览，合并报告仍只在交付后开放。 */
public final class LiveReportTest {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    public static void main(String[] args) throws Exception {
        var req = new Support.Request("DEMO001", "即时报告企业", "2025", "贷前尽调", "tester", "agentscope", map());
        var root = Files.createTempDirectory("live-report-");
        var id = "c".repeat(32);
        var job = new Job(id, req, root, Support.now(), "");
        job.status = "running";
        job.trail.publishReport("industry", "# 行业分析\n\n## 行业概况\n\n即时报告正文\n\n## 产业链分析\n\n产业链内容");
        job.trail.publishReport("due_diligence", "# 尽调主引擎\n\n## 核心结论\n\n尽调正文");
        new com.credit.job.JobStore(root).save(job);

        var app = new Main(root, Map.of());
        app.jobs.put(id, job);
        var server = CreditIntegrationTest.server(app);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try {
            check(Files.isRegularFile(root.resolve(id + "/reports/live/industry.md")),
                    "single skill report is written as soon as the agent completes");

            var status = Support.obj(Support.parse(CreditIntegrationTest.get(base, "/api/jobs/" + id).body()));
            var live = Support.obj(status.get("live_reports"));
            check(live.containsKey("industry"), "running snapshot exposes finished skill report");
            check(!live.containsKey("financial"), "unfinished skill report is not exposed");
            check(!status.containsKey("reports"), "live reports do not count as formal delivery");

            var raw = CreditIntegrationTest.get(base, "/api/jobs/" + id + "/reports/industry");
            check(raw.statusCode() == 200 && raw.body().contains("即时报告正文"),
                    "running job serves finished skill report");
            check(CreditIntegrationTest.get(base, "/api/jobs/" + id + "/reports/financial").statusCode() == 404,
                    "unfinished skill report returns not found");
            check(CreditIntegrationTest.get(base, "/api/jobs/" + id + "/reports/html").statusCode() == 404,
                    "merged report stays unavailable while running");

            var view = CreditIntegrationTest.get(base, "/api/jobs/" + id + "/reports/industry/view");
            check(view.statusCode() == 200 && view.body().startsWith("<!doctype html>")
                    && view.body().contains("即时报告正文"), "single report has an embeddable HTML view");

            check(view.body().contains("data-skill=\"industry\"")
                            && view.body().contains(".skill-tabs{display:none!important}")
                            && !view.body().contains("<aside class=\"sidebar\""),
                    "single report reuses the embedded skill panel instead of the old sidebar layout");
            check(Support.resource("templates/report.css")
                            .contains("html.embedded .skill-tabs { display:none!important; }"),
                    "embedded report hides inner skill tabs so the workbench has one tab row");
            var editorView = CreditIntegrationTest.get(base, "/api/jobs/" + id + "/reports/due_diligence/view");
            check(editorView.statusCode() == 200
                            && editorView.body().contains("<div data-dealer-editor>")
                            && editorView.body().contains("<details class=\"original-due-report\">"),
                    "due diligence preview uses the current online editor, not the legacy report body");
            // 重启后仍能按磁盘文件发现即时报告，不依赖内存注册表。
            var restarted = new Main(root, Map.of());
            try {
                var restored = restarted.jobs.get(id);
                check(restored != null && restored.trail.liveReport("industry") != null,
                        "live report is rediscovered from disk after restart");
            } finally { restarted.shutdown(); }
        } finally {
            server.stop(0);
            app.shutdown();
        }
        System.out.println("PASS " + checks + " live single-skill report assertions");
    }
}
