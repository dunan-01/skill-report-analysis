package com.credit;

import static com.credit.Support.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** 审计追踪。记录调查全过程的步骤事件（emit），写入 audit.jsonl，支持 SSE 流式查询（after）。 */
final class AuditTrail {

    /** runs/{jobId}/ 输出目录 */
    final Path root;

    /** 原始调查请求 */
    final Support.Request request;

    /** 任务 ID（目录名），32 位 hex */
    final String id;

    /** 事件序列号递增 */
    int sequence;
    Path parent;
    String retryAgent = "", retryStep = "";
    ModelRuntime runtime = new ModelRuntime(Map.of());
    Map<String,Agents.Result> partial = Map.of();
    String outcome = "succeeded";

    /** 全部事件列表 */
    final List<Map<String, Object>> events = new ArrayList<>();

    /** 实时回调（SSE 推送用） */
    Consumer<Map<String, Object>> sink;

    AuditTrail(Path root, Support.Request r) {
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

    synchronized void emit(String agent, String step, String status, String message, Object... details) {
        Support.Node node = NODES.stream()
                .filter(n -> n.key().equals(agent))
                .findFirst()
                .orElse(null);

        String category;
        if (step.startsWith("skill_step:")) {
            category = "技能业务步骤";
        } else if (step.startsWith("tool:")) {
            category = "数据接口及工具调用";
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

    synchronized List<Map<String, Object>> after(int after) {
        return events.stream()
                .filter(e -> ((Number) e.get("id")).intValue() > after)
                .toList();
    }
}
