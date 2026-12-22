package com.credit.pipeline;

import com.credit.support.AuditTrail;
import com.credit.agent.Handoff;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static com.credit.support.Support.*;

/** Snapshot delivered reports before scheduling. Never fall back to a full investigation. */
public record SingleAgentRun(String target, String sourceId, Map<String,String> reports,
                             Map<String,String> handoffs, Set<String> limited, Object inputData, List<Map<String,Object>> steps, Map<String,Object> review) {
    public static SingleAgentRun capture(String target, AuditTrail source, Map<String,Path> artifacts) {
        var reports = new LinkedHashMap<String,String>();
        var handoffs = new LinkedHashMap<String,String>();
        var limited = new HashSet<String>();
        try {
            var summary = obj(parse(Files.readString(artifacts.get("summary"))));
            var agents = obj(summary.get("agents"));
            for (var n : NODES) {
                String key = n.key();
                if (target.equals(key)) continue;
                var path = artifacts.get(key);
                if (path == null || !path.toRealPath().startsWith(source.root.toRealPath()))
                    throw new IOException();
                String body = Files.readString(path);
                if (body.isBlank()) throw new IOException();
                reports.put(key, body);
                if ("limited".equals(obj(agents.get(key)).get("status")) || arr(summary.get("limited_agents")).contains(key))
                    limited.add(key);
                var file = source.root.resolve("handoffs/"+key+".json");
                if (Files.exists(file)) {
                    if (!file.toRealPath().startsWith(source.root.toRealPath())) throw new IOException();
                    var value = Files.readString(file);
                    if (!sha(body).equals(obj(parse(value)).get("report_sha256"))) throw new IOException();
                    handoffs.put(key,value);
                } else handoffs.put(key,Handoff.legacy(key,body,limited.contains(key)));
            }
            var steps = source.after(0).stream().filter(e -> reports.containsKey(e.get("agent"))
                    && str(e.get("step")).startsWith("skill_step:")
                    && Set.of("succeeded","limited","skipped").contains(e.get("status"))).toList();
            var review=map();
            Path saved=artifacts.get("redline_review");
            if (saved!=null && Files.isRegularFile(saved) && saved.toRealPath().startsWith(source.root.toRealPath()))
                review.putAll(obj(parse(Files.readString(saved))));
            return new SingleAgentRun(target, source.id, reports, handoffs, limited, summary.get("input_data"), steps,review);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("原调查报告或摘要不完整，无法单独重新调查。未启动其他智能体。", e);
        }
    }

    void publish(AuditTrail audit) throws InterruptedException {
        for (var e : steps) {
            audit.emit(str(e.get("agent")), str(e.get("step")), str(e.get("status")), str(e.get("action")),
                    "reused", true, "source_job", sourceId, "summary", e.get("summary"),
                    "missing_sources", e.get("missing_sources"), "evidence_refs", e.get("evidence_refs"),
                    "unavailable_refs", e.get("unavailable_refs"), "step_focus", e.get("step_focus"),
                    "validation_level",e.get("validation_level"),"affects_delivery",e.get("affects_delivery"),
                    "core_step",e.get("core_step"),"warnings",e.get("warnings"),"blocking_errors",e.get("blocking_errors"),
                    "adjustments",e.get("adjustments"),"correction_mode",e.get("correction_mode"),
                    "summary_origin", e.get("summary_origin"));
        }
        for (var entry : reports.entrySet()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String key = entry.getKey();
            write(audit.root.resolve("handoffs/"+key+".json"),handoffs.get(key));
            audit.publishReport(key, entry.getValue(), sourceId);
            audit.emit(key, "agent", limited.contains(key) ? "limited" : "succeeded",
                    limited.contains(key) ? "沿用原调查受限稿，须人工复核" : "沿用原调查报告，本次未重新执行",
                    "reused", true, "source_job", sourceId);
        }
    }
}
