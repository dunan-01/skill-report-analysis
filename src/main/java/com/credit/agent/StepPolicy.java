package com.credit.agent;

import java.util.*;
import static com.credit.support.Support.*;

/** Configuration can tighten soft checks, never waive evidence or identity verification. */
public final class StepPolicy {
    private StepPolicy() {}
    private static final Map<String,Object> RULES=obj(parse(resource("rules/step-validation.json")));
    private static final Map<String,Object> ACTIONS=obj(RULES.get("actions"));
    static final int CORRECTIONS=number("max_corrections",0,1);
    static final int REPORT_CORRECTIONS=number("max_report_corrections",0,5);
    static final int TARGET=number("summary_target",50,2000);
    static final int HISTORY=number("summary_history_limit",TARGET,3000);
    static final int MAX=number("summary_max",HISTORY,8000);
    static final int MODEL_REFS=number("model_evidence_max",1,40);
    static final int REFS=number("evidence_max",1,80);
    private static int number(String key,int low,int high) {
        if (RULES.get(key) instanceof Integer n && n>=low && n<=high) return n;
        throw new IllegalArgumentException("step-validation.json 数值越界 "+key);
    }
    static boolean repair(String key) { return "repair".equals(ACTIONS.get(key)); }
    static boolean restrict(Node node,String id) {
        return node.core(id) || !"step_limited".equals(ACTIONS.get("non_core_failure"));
    }
    static boolean warnGap() { return "warn".equals(ACTIONS.get("incomplete_gap")); }
    public static void check(List<Node> nodes) {
        var allowed=Map.of("extra_fields",Set.of("repair","reject"),"redundant_metadata",Set.of("repair","reject"),
                "invalid_signals",Set.of("repair","reject"),"incomplete_gap",Set.of("warn","ignore"),
                "non_core_failure",Set.of("step_limited","report_limited"),"core_failure",Set.of("report_limited"));
        if (MODEL_REFS>REFS || !Integer.valueOf(1).equals(RULES.get("version")) || !RULES.keySet().equals(Set.of("version","actions",
                "max_corrections","max_report_corrections","summary_target","summary_history_limit","summary_max","evidence_max","model_evidence_max"))
                || !allowed.keySet().equals(ACTIONS.keySet()))
            throw new IllegalArgumentException("step-validation.json 版本或配置项错误");
        allowed.forEach((key,choices)->{
            if (!choices.contains(str(ACTIONS.get(key)))) throw new IllegalArgumentException("步骤校验动作无效 "+key);
        });
        for (var node:nodes) {
            var ids=Skills.checklist(node).stream().map(Skills.Step::id).toList();
            if (!ids.containsAll(node.coreSteps()) || new HashSet<>(node.coreSteps()).size()!=node.coreSteps().size())
                throw new IllegalArgumentException("核心步骤不存在或重复 "+node.key());
        }
    }
}
