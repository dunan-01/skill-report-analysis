package com.credit.support;
import com.credit.agent.Agents;
import com.credit.agent.Skills;
import static com.credit.support.Support.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** 审计追踪。记录调查全过程的步骤事件（emit），写入 audit.jsonl，支持 SSE 流式查询（after）。 */
public final class AuditTrail {

    /** runs/{jobId}/ 输出目录 */
    public final Path root;

    /** 原始调查请求 */
    public final Support.Request request;

    /** 任务 ID（目录名），32 位 hex */
    public final String id;

    /** 事件序列号递增 */
    public int sequence;
    public Path parent;
    public String retryAgent = "", retryStep = "";
    public ModelRuntime runtime = new ModelRuntime(Map.of());
    public Map<String,Agents.Result> partial = Map.of();
    public String outcome = "succeeded";

    /** 全部事件列表 */
    public final List<Map<String, Object>> events = new ArrayList<>();

    /** 实时回调（SSE 推送用） */
    public Consumer<Map<String, Object>> sink;

    /** 单技能报告即时落盘路径。agent 完成即可查看，不等待全量合并报告。 */
    public final Map<String, Path> liveReports = new ConcurrentHashMap<>();

    public AuditTrail(Path root, Support.Request r) {
        this.root = root;
        this.request = r;
        this.id = root.getFileName().toString();
        try {
            Files.createDirectories(root);
            Path auditFile = root.resolve("audit.jsonl");
            if (Files.exists(auditFile)) {
                for (String line : Files.readAllLines(auditFile)) {
                    if (line.isBlank()) continue;
                    Map<String, Object> e = obj(parse(line));
                    this.sequence = Math.max(this.sequence, ((Number) e.get("id")).intValue());
                    Map<String, Object> enriched = new LinkedHashMap<>(e);
                    enriched.put("message", e.get("action"));
                    enriched.put("audit", e);
                    this.events.add(enriched);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized void emit(String agent, String step, String status, String message, Object... details) {
        Support.Node node = NODES.stream()
                .filter(n -> n.key().equals(agent))
                .findFirst()
                .orElse(null);

        String category;
        if (step.startsWith("skill_step:")) {
            category = "技能业务步骤";
        } else if (step.startsWith("tool:")) {
            category = "数据接口及工具调用";
        } else if (step.startsWith("model:")) {
            category = "模型调用审计";
        } else {
            category = switch (step) {
                case "dependencies"  -> "上游材料交接";
                case "validation"    -> "报告交付校验";
                case "report"        -> "报告生成";
                case "agent"         -> "智能体生命周期";
                case "output"        -> "报告归档";
                default              -> "调查任务";
            };
        }

        String skillVersion = "workflow";
        if (node != null) {
            var matcher = Pattern.compile("(?m)^version:\\s*(.+)$")
                    .matcher(Skills.text(node));
            skillVersion = matcher.find() ? matcher.group(1).strip() : "未声明";
        }

        int seq = this.sequence = this.sequence + 1;

        Map<String, Object> entry = map(
            "id",        seq,
            "audit_id",  id + ":" + seq,
            "task_id",   id,
            "agent",     agent,
            "step",      step,
            "time",      now()
        );
        entry.putAll(request.context());
        entry.putAll(map(
            "skill",         node != null ? node.skill() : "workflow",
            "skill_version", skillVersion,
            "category",      category,
            "provider",      node != null ? node.provider() : null,
            "action",        message,
            "status",        status
        ));
        entry.putAll(map(details));

        try {
            Files.writeString(root.resolve("audit.jsonl"),
                    json(entry) + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            entry.put("persistence", "failed");
            System.err.println("审计日志落盘失败，内存记录仍可导出");
        }

        Map<String, Object> event = new LinkedHashMap<>(entry);
        event.put("message", message);
        event.put("audit", entry);
        this.events.add(event);
        notifyAll();

        if (sink != null) {
            try {
                sink.accept(event);
            } catch (Exception e) {
                System.err.println("过程通知失败，调查继续执行。");
            }
        }
    }

    /** 模型请求明细落盘到 diagnostics/<agent>/<file>，每次一行 JSON，便于定位耗时和重试。 */
    public synchronized void diagnostic(String agent, String file, Map<String, Object> record) {
        try {
            Path dir = root.resolve("diagnostics").resolve(agent);
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(file), json(record) + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("模型诊断明细写入失败");
        }
    }

    /** 智能体完成时立即保存单技能报告，后续统一归档仍使用独立的正式路径。 */
    public void publishReport(String agent, String report) {
        publishReport(agent, report, "");
    }

    public void publishReport(String agent, String report, String sourceId) {
        if (agent == null || agent.isBlank() || report == null) return;
        var path = root.resolve("reports").resolve("live").resolve(agent + ".md");
        Support.write(path, report);
        liveReports.put(agent, path);
        emit(agent, "report", "succeeded", sourceId.isEmpty() ? "单技能报告已生成，可在报告产出中查看" : "沿用原调查报告",
                "reused", !sourceId.isEmpty(), "source_job", sourceId,
                "report_path", root.relativize(path).toString());
    }

    /** 读取已即时保存的单技能报告；服务重启后也能从磁盘重新发现。 */
    public Path liveReport(String agent) {
        if (agent == null || agent.isBlank()) return null;
        var cached = liveReports.get(agent);
        if (cached != null && Files.isRegularFile(cached)) return cached;
        var path = root.resolve("reports").resolve("live").resolve(agent + ".md");
        if (Files.isRegularFile(path)) {
            liveReports.put(agent, path);
            return path;
        }
        return null;
    }

    public synchronized List<Map<String, Object>> after(int after) {
        return events.stream()
                .filter(e -> ((Number) e.get("id")).intValue() > after)
                .toList();
    }
}
