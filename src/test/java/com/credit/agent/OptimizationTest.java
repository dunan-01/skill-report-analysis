package com.credit.agent;

import com.credit.support.AuditTrail;
import com.credit.support.ModelRuntime;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static com.credit.support.Support.*;

/** P1 优化回归：确定性步骤、无数据跳过、并发容量指标。 */
public class OptimizationTest {
    static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        var request = new Request("DEMO001", "优化验证企业", "2025", "贷前尽调", "tester", "agentscope", map());
        var root = Files.createTempDirectory("p1-optimization-");
        var industry = node("industry");
        var steps = Skills.steps(industry);
        var step0 = steps.get(0);
        check(DeterministicSteps.handles(industry, step0), "step 0 is deterministic for industry");
        check(!DeterministicSteps.handles(industry, steps.get(1)), "step 1 stays model driven");

        // 有数据：step 0 由 Java 产出，其余步骤按合并分组调用模型。
        var withData = new Toolbox(industry, request);
        var trail = new AuditTrail(root.resolve("with-data"), request);
        AgentScopeAgent.prepareRequiredData(withData, trail);
        check(!withData.successfulTools.isEmpty(), "mock required data prepared");
        var deterministic = DeterministicSteps.result(industry, step0, withData);
        check("completed".equals(deterministic.get("status"))
                && str(deterministic.get("summary")).contains("数据确认完成")
                && !arr(deterministic.get("missing_sources")).contains("错误结论"), "deterministic summary from actual data");
        var calls = new AtomicInteger();
        SkillExecution.execute(prompt -> {
            calls.incrementAndGet();
            return new AgentScopeAgent.Response(json(map("status", "completed", "summary", "已整理本步骤材料。",
                    "evidence_refs", List.of())), null);
        }, industry, "task", root.resolve("with-data-diag"), withData, trail);
        check(calls.get() == steps.size() - 1, "deterministic step skipped: " + calls.get());
        var first = obj(withData.skillStepEvents.get(0));
        check("java_rule".equals(first.get("summary_origin")) && "java_deterministic".equals(first.get("parse_method"))
                && "succeeded".equals(first.get("status")), "step 0 audited as java deterministic");
        check(withData.skillStepEvents.stream().anyMatch(e -> "model_reported".equals(obj(e).get("summary_origin"))),
                "other steps remain model reported");

        // 无任何数据且必需工具已失败：不再为后续步骤调用模型。
        var empty = new Toolbox(industry, request);
        empty.requiredToolFailures.put("get_industry_data", map("status", "failed"));
        var emptyTrail = new AuditTrail(root.resolve("no-data"), request);
        check(DeterministicSteps.noData(empty), "no data detected");
        var skippedCalls = new AtomicInteger();
        SkillExecution.execute(prompt -> {
            skippedCalls.incrementAndGet();
            return new AgentScopeAgent.Response("{}", null);
        }, industry, "task", root.resolve("no-data-diag"), empty, emptyTrail);
        check(skippedCalls.get() == 0, "no model calls when no data source is available");
        check(empty.degraded && empty.skillStepEvents.size() == steps.size()
                && empty.skillStepEvents.stream().skip(1).allMatch(e -> "system_limited".equals(obj(e).get("summary_origin"))),
                "all later steps marked system limited without inference");

        // 并发容量审计：排队等待占比可用于评估槽位配置。
        var runtime = new ModelRuntime(Map.of("LLM_MAX_CONCURRENCY", "2", "LLM_TIMEOUT_SECONDS", "60"));
        runtime.record("industry", 100, true, null, 300, 1);
        var capacity = runtime.capacity();
        check(((Number) capacity.get("max_concurrency")).intValue() == 2
                && ((Number) capacity.get("slot_wait_ms")).longValue() == 300
                && ((Number) capacity.get("model_duration_ms")).longValue() == 100
                && ((Number) capacity.get("slot_wait_ratio")).doubleValue() == 0.75d, "capacity audit fields");
        System.out.println("PASS deterministic step, no-data skip and model capacity audit");
    }
}
