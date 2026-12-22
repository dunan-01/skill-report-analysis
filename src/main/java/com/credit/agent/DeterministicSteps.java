package com.credit.agent;

import com.credit.support.Support;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.credit.support.Support.arr;
import static com.credit.support.Support.map;
import static com.credit.support.Support.obj;
import static com.credit.support.Support.parse;
import static com.credit.support.Support.resource;
import static com.credit.support.Support.str;

/** 确定性步骤由 Java 直接产出结果，不调用模型；无任何数据源时跳过后续模型推理。 */
final class DeterministicSteps {
    private static final Map<String, Object> CONFIG = obj(parse(resource("skill-context.json")));
    private static final Map<String, Set<String>> STEPS = load();

    private DeterministicSteps() {}

    private static Map<String, Set<String>> load() {
        var result = new java.util.HashMap<String, Set<String>>();
        obj(CONFIG.get("deterministic_steps")).forEach((nodeKey, raw) -> {
            var ids = new LinkedHashSet<String>();
            for (Object id : arr(raw)) ids.add("skill_step:" + str(id));
            result.put(nodeKey, Set.copyOf(ids));
        });
        return Map.copyOf(result);
    }

    static boolean handles(Support.Node node, Skills.Step step) {
        return node.strategy().direct() || STEPS.getOrDefault(node.key(), Set.of()).contains(step.id());
    }

    /** 数据确认步骤：只依据程序实际取得的数据源和失败记录生成结论，不依赖模型推断。 */
    static Map<String, Object> result(Support.Node node, Skills.Step step, Toolbox box) {
        var available = new ArrayList<String>();
        for (String tool : box.successfulTools) available.add(Skills.toolLabel(node.key(), tool));
        for (String tool : box.preparedData.keySet())
            if (!box.successfulTools.contains(tool)) available.add(Skills.toolLabel(node.key(), tool));
        int upstream = box.upstreamInputs.size();
        boolean materials = !str(box.request.materials().get("text")).isBlank();
        var missing = new ArrayList<String>();
        for (String tool : box.requiredToolFailures.keySet()) missing.add(Skills.toolLabel(node.key(), tool));
        if (missing.size() > 20) missing = new ArrayList<>(missing.subList(0, 20));

        boolean any = !available.isEmpty() || upstream > 0 || materials;
        var summary = new StringBuilder("数据确认完成：");
        if (any) {
            var parts = new ArrayList<String>();
            if (!available.isEmpty()) {
                int limit = Math.min(5, available.size());
                String labels = String.join("、", available.subList(0, limit))
                        + (available.size() > limit ? " 等 " + available.size() + " 项" : "");
                parts.add("已取得数据源 " + labels);
            }
            if (upstream > 0) parts.add("上游结果 " + upstream + " 项");
            if (materials) parts.add("用户材料已提供");
            summary.append(String.join("；", parts)).append("。");
        } else {
            summary.append("未取得任何可用数据源或用户材料。");
        }
        if (!missing.isEmpty()) summary.append("未取得：").append(String.join("、", missing)).append("。");
        else if (!any) missing.add("未取得可用数据源");

        var refs = new ArrayList<Object>();
        if (node.strategy().direct()) refs.addAll(box.evidence.upstreamIds().values());
        if (materials) refs.add("user_materials/text");
        return map("status", any ? "completed" : "insufficient_data",
                "summary", summary.toString(),
                "evidence_refs", refs,
                "missing_sources", missing,
                "risk_signals", List.of());
    }

    /** 必需数据源实际尝试后全部失败，且没有任何可用数据、上游结果或用户材料时，后续步骤不再调用模型做无依据推理。 */
    static boolean noData(Toolbox box) {
        return !box.requiredToolFailures.isEmpty()
                && box.successfulTools.isEmpty() && box.preparedData.isEmpty()
                && box.upstreamInputs.isEmpty()
                && str(box.request.materials().get("text")).isBlank();
    }

    static Map<String, Object> skipped(Support.Node node, Toolbox box) {
        var missing = new ArrayList<String>();
        for (String tool : box.requiredToolFailures.keySet()) missing.add(Skills.toolLabel(node.key(), tool));
        if (missing.size() > 20) missing = new ArrayList<>(missing.subList(0, 20));
        if (missing.isEmpty()) missing.add("未取得可用数据源");
        return map("status", "insufficient_data",
                "summary", "未取得任何可用数据源，本步骤跳过模型推理，结论待核实。",
                "evidence_refs", List.of(),
                "missing_sources", missing,
                "risk_signals", List.of());
    }
}
