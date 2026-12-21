package com.credit.web;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.report.Reports;
import com.credit.report.ReportLimitations;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.regex.Pattern;

/** 报告视图投影：不改写归档文件，只在读取时把历史/受限报告投影成当前应展示的形态。 */
public final class ReportViews {

    private ReportViews() {}

    /** 历史任务中的停用技能事件不重新引入 SSE 回放。 */
    public static boolean enabledEvent(Map<String, Object> event) {
        String agent = Support.str(event.get("agent"));
        return agent.equals("system") || Support.NODES.stream().anyMatch(n -> n.key().equals(agent));
    }

    public static String currentReportView(Job job, String archived) throws IOException {
        long tabs = Pattern.compile("data-panel=\"[^\"]+\"").matcher(archived).results().count();
        boolean rebuild=ReportLimitations.legacyNotice(archived)
                && Support.NODES.stream().allMatch(n -> job.artifacts.containsKey(n.key()));
        if (tabs == Support.NODES.size() && !rebuild) {
            if (archived.contains("<div data-dealer-editor>")) return Reports.refreshDealerEditor(archived);
            // 旧版九技能报告直接复用已归档的 HTML，避免重新渲染其他报告。
            int index = Support.NODES.stream().map(Support.Node::key).toList().indexOf("due_diligence");
            int panel = archived.indexOf("<section id=\"section-" + index + "\"");
            if (index < 0 || panel < 0) return archived;
            int from = archived.indexOf('>', panel) + 1;
            int to = archived.indexOf("</section>", from);
            if (from == 0 || to < from) return archived;
            return archived.substring(0, from)
                    + Reports.editableDueReport(archived.substring(from, to))
                    + archived.substring(to);
        }
        var reports = new java.util.LinkedHashMap<String, String>();
        for (var node : Support.NODES)
            reports.put(node.key(), job.artifacts.containsKey(node.key())
                    ? ReportLimitations.historical(Files.readString(job.artifacts.get(node.key())))
                    : "# " + node.label() + "\n\n本历史调查未执行此新增技能，无可用报告。");
        var timestamp = Pattern.compile("<time datetime=\"([^\"]+)\"").matcher(archived);
        String generatedAt = timestamp.find()
                ? timestamp.group(1)
                : job.finished == null ? job.started : job.finished;
        return Reports.render(reports, job.r, generatedAt);
    }
}
