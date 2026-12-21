package com.credit.pipeline;

import com.credit.support.AuditTrail;
import com.credit.support.Support;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.credit.support.Support.arr;
import static com.credit.support.Support.map;
import static com.credit.support.Support.obj;
import static com.credit.support.Support.parse;
import static com.credit.support.Support.str;

/** 原生结构化输出 A/B 对照：同一请求、同一数据分别以 LLM_NATIVE_STEPS=true/false 各跑一次，比较耗时、证据数量、错误率与降级率。 */
public final class NativeAb {
    private NativeAb() {}

    public static Map<String, Object> compare(Support.Request req, Map<String, String> baseEnv, Path runsDir)
            throws Exception {
        Files.createDirectories(runsDir);
        var result = new LinkedHashMap<String, Object>();
        for (boolean nativeMode : new boolean[]{true, false}) {
            var env = new HashMap<>(baseEnv == null ? Map.of() : baseEnv);
            env.put("LLM_NATIVE_STEPS", String.valueOf(nativeMode));
            var runDir = runsDir.resolve(UUID.randomUUID().toString().replace("-", ""));
            var trail = new AuditTrail(runDir, req);
            long started = System.nanoTime();
            String error = "";
            Map<String, Path> artifacts = Map.of();
            try {
                artifacts = Analysis.run(req, trail, env);
            } catch (Exception failure) {
                error = Support.redact(Objects.toString(failure.getMessage(), failure.getClass().getSimpleName()));
            }
            long wallMs = (System.nanoTime() - started) / 1_000_000;
            var metrics = metrics(trail, artifacts, wallMs, error);
            metrics.put("run_id", trail.id);
            metrics.put("run_dir", runDir.toString());
            result.put(nativeMode ? "native" : "baseline", metrics);
        }
        result.put("summary", comparison(obj(result.get("native")), obj(result.get("baseline"))));
        return result;
    }

    static Map<String, Object> metrics(AuditTrail trail, Map<String, Path> artifacts, long wallMs, String error) {
        int total = 0, succeeded = 0, limited = 0, skipped = 0, failed = 0, degraded = 0, corrections = 0;
        int refsTotal = 0, refsSteps = 0, refsMax = 0, nativeCalls = 0, nonNativeCalls = 0;
        var parseMethods = new LinkedHashMap<String, Object>();
        var statusCounts = new LinkedHashMap<String, Object>();
        for (var event : trail.events) {
            String step = str(event.get("step"));
            if ("model:call".equals(step) && !"running".equals(str(event.get("status")))) {
                if (Boolean.TRUE.equals(event.get("native_steps"))) nativeCalls++;
                else nonNativeCalls++;
                continue;
            }
            if (!step.startsWith("skill_step:")) continue;
            String status = str(event.get("status"));
            if ("retrying".equals(status)) {
                corrections++;
                continue;
            }
            if (!List.of("succeeded", "limited", "skipped", "failed").contains(status)) continue;
            total++;
            switch (status) {
                case "succeeded" -> succeeded++;
                case "limited" -> limited++;
                case "skipped" -> skipped++;
                default -> failed++;
            }
            if ("system_limited".equals(event.get("summary_origin"))) degraded++;
            String resultStatus = str(event.get("result_status"));
            if (!resultStatus.isEmpty()) statusCounts.merge(resultStatus, 1L, NativeAb::add);
            String parseMethod = str(event.get("parse_method"));
            if (!parseMethod.isEmpty()) parseMethods.merge(parseMethod, 1L, NativeAb::add);
            if (event.get("evidence_refs") instanceof List<?> refs) {
                refsTotal += refs.size();
                refsSteps++;
                refsMax = Math.max(refsMax, refs.size());
            }
        }

        long calls = 0, httpRequests = 0, retries = 0, modelDuration = 0, slotWait = 0, errors = 0;
        long inputTokens = 0, outputTokens = 0;
        var usage = obj(trail.runtime.snapshot());
        for (var value : usage.values()) {
            var stats = obj(value);
            calls += number(stats.get("calls"));
            httpRequests += number(stats.get("http_requests"));
            retries += number(stats.get("retries"));
            modelDuration += number(stats.get("duration_ms"));
            slotWait += number(stats.get("slot_wait_ms"));
            errors += number(stats.get("errors"));
            inputTokens += number(stats.get("input_tokens"));
            outputTokens += number(stats.get("output_tokens"));
        }

        int reportChars = 0;
        for (var path : artifacts.values()) {
            try {
                reportChars += Files.readString(path).length();
            } catch (Exception ignored) {
                // 缺失报告不影响指标汇总
            }
        }

        return map(
                "status", error.isEmpty() ? trail.outcome : "failed",
                "error", error,
                "wall_ms", wallMs,
                "steps_total", total,
                "steps_succeeded", succeeded,
                "steps_limited", limited,
                "steps_skipped", skipped,
                "steps_failed", failed,
                "steps_degraded", degraded,
                "corrections", corrections,
                "error_rate", ratio(failed + degraded, total),
                "degrade_rate", ratio(degraded, total),
                "evidence_refs_total", refsTotal,
                "evidence_refs_avg", refsSteps == 0 ? 0.0d : round(refsTotal * 1.0d / refsSteps),
                "evidence_refs_max", refsMax,
                "parse_methods", parseMethods,
                "native_calls", nativeCalls,
                "non_native_calls", nonNativeCalls,
                "result_status", statusCounts,
                "model_calls", calls,
                "http_requests", httpRequests,
                "retries", retries,
                "model_duration_ms", modelDuration,
                "slot_wait_ms", slotWait,
                "model_errors", errors,
                "input_tokens", inputTokens,
                "output_tokens", outputTokens,
                "report_chars", reportChars,
                "limited_agents", limitedAgents(artifacts));
    }

    private static List<Object> limitedAgents(Map<String, Path> artifacts) {
        Path summary = artifacts.get("summary");
        if (summary == null || !Files.isRegularFile(summary)) return List.of();
        try {
            return arr(obj(parse(Files.readString(summary))).get("limited_agents"));
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static Map<String, Object> comparison(Map<String, Object> nativeMetrics, Map<String, Object> baselineMetrics) {
        var summary = new LinkedHashMap<String, Object>();
        summary.put("native_wall_ms", nativeMetrics.get("wall_ms"));
        summary.put("baseline_wall_ms", baselineMetrics.get("wall_ms"));
        summary.put("wall_ms_delta", number(nativeMetrics.get("wall_ms")) - number(baselineMetrics.get("wall_ms")));
        summary.put("native_error_rate", nativeMetrics.get("error_rate"));
        summary.put("baseline_error_rate", baselineMetrics.get("error_rate"));
        summary.put("native_degrade_rate", nativeMetrics.get("degrade_rate"));
        summary.put("baseline_degrade_rate", baselineMetrics.get("degrade_rate"));
        summary.put("native_evidence_refs_avg", nativeMetrics.get("evidence_refs_avg"));
        summary.put("baseline_evidence_refs_avg", baselineMetrics.get("evidence_refs_avg"));
        summary.put("native_http_requests", nativeMetrics.get("http_requests"));
        summary.put("baseline_http_requests", baselineMetrics.get("http_requests"));
        boolean nativeOk = "succeeded".equals(str(nativeMetrics.get("status")))
                && number(nativeMetrics.get("steps_failed")) == 0;
        boolean baselineOk = "succeeded".equals(str(baselineMetrics.get("status")))
                && number(baselineMetrics.get("steps_failed")) == 0;
        summary.put("recommended", !nativeOk && baselineOk ? "baseline"
                : nativeOk && !baselineOk ? "native"
                : number(nativeMetrics.get("wall_ms")) <= number(baselineMetrics.get("wall_ms")) ? "native" : "baseline");
        return summary;
    }

    private static double ratio(long part, long total) {
        return total == 0 ? 0.0d : round(part * 1.0d / total);
    }

    private static double round(double value) {
        return Math.round(value * 10000.0d) / 10000.0d;
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static Object add(Object a, Object b) {
        return (Long) a + (Long) b;
    }
}
