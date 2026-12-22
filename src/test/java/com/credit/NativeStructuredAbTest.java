package com.credit;

import com.credit.pipeline.NativeAb;
import com.credit.support.Support;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import static com.credit.support.Support.*;

/** P0-8：同一批数据、同一组步骤下，LLM_NATIVE_STEPS 开关的 A/B 对照回归。 */
public class NativeStructuredAbTest {
    static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        var request = new Request("DEMO001", "原生结构化对照企业", "2025", "贷前尽调", "tester", "agentscope", map());
        try (var model = new ModelStub(request)) {
            var env = new HashMap<>(model.env());
            env.put("JOB_CONCURRENCY", "1");
            var runs = Files.createTempDirectory("native-ab-");
            var result = NativeAb.compare(request, env, runs);
            var nativeRun = obj(result.get("native"));
            var baseline = obj(result.get("baseline"));
            for (String key : new String[]{"native", "baseline"}) {
                var metrics = obj(result.get(key));
                check("succeeded".equals(metrics.get("status")), key + " completed: " + metrics.get("error"));
                check(((Number) metrics.get("steps_total")).intValue() == 14, key + " ran all 14 phases");
                check(((Number) metrics.get("steps_failed")).intValue() == 0, key + " no failed step");
                check(((Number) metrics.get("evidence_refs_total")).intValue() > 0, key + " has evidence refs");
                check(((Number) metrics.get("model_calls")).intValue() > 0, key + " has model calls");
                check(((Number) metrics.get("http_requests")).intValue() >= ((Number) metrics.get("model_calls")).intValue(),
                        key + " http attempts cover model calls");
                check(Files.isDirectory(java.nio.file.Path.of(str(metrics.get("run_dir")))), key + " run dir kept");
            }
            check(((Number) nativeRun.get("native_calls")).intValue() > 0
                    && ((Number) nativeRun.get("non_native_calls")).intValue() == 0,
                    "native mode sends response_format: " + nativeRun.get("native_calls"));
            check(((Number) baseline.get("non_native_calls")).intValue() > 0
                    && ((Number) baseline.get("native_calls")).intValue() == 0,
                    "baseline uses tool-based structured output: " + baseline.get("non_native_calls"));
            var summary = obj(result.get("summary"));
            check("native".equals(summary.get("recommended")) || "baseline".equals(summary.get("recommended")),
                    "comparison recommends a mode");
            check(summary.containsKey("wall_ms_delta") && summary.containsKey("native_error_rate")
                    && summary.containsKey("baseline_error_rate"), "comparison carries rates and timing");
            System.out.println("AB native=" + json(nativeRun));
            System.out.println("AB baseline=" + json(baseline));
            System.out.println("PASS native structured A/B comparison (14 phases each, parse method and metrics differ)");
        }
    }
}
