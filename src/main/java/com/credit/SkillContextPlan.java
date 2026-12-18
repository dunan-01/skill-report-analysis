package com.credit;

import java.util.*;
import static com.credit.Support.*;

/** 标题随 Skill 定义匹配，调整步骤顺序不会改变取数范围。仅决定已查询资料的投影。 */
record SkillContextPlan(List<String> tools, List<String> codes, int years, boolean detail, int budget) {
    private static final Map<String,Object> CONFIG = obj(parse(resource("skill-context.json")));
    static final int HISTORY = limit(CONFIG, "history_budget_chars", 6000, 500, 50000);
    private static final int DEFAULT = limit(CONFIG,"default_budget_chars",28000,4000,150000);
    private static final Map<String,SkillContextPlan> PLANS = load();

    private static int limit(Map<String,Object> data,String key,int fallback,int min,int max) {
        int n = Integer.parseInt(str(data.getOrDefault(key,fallback)));
        if (n < min || n > max) throw new IllegalArgumentException("上下文配置越界 "+key);
        return n;
    }

    private static List<String> names(Map<String,Object> rule,String key) {
        if (!(rule.getOrDefault(key,List.of()) instanceof List<?> list))
            throw new IllegalArgumentException("上下文配置应为数组 "+key);
        return list.stream().map(Support::str).distinct().toList();
    }

    private static Map<String,SkillContextPlan> load() {
        var plans = new HashMap<String,SkillContextPlan>();
        obj(CONFIG.get("skills")).forEach((skill, rules) -> {
            var node = NODES.stream().filter(n -> n.skill().equals(skill)).findFirst().orElseThrow();
            var steps = Skills.steps(node);
            obj(rules).forEach((title,value) -> {
                var step = steps.stream().filter(s -> s.label().endsWith("："+title)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("未找到配置步骤 "+skill+"/"+title));
                var rule = obj(value);
                var plan = new SkillContextPlan(names(rule,"tools"),names(rule,"codes"),
                        limit(rule,"years",3,1,10),Boolean.TRUE.equals(rule.get("detail")),
                        limit(rule,"budget_chars",DEFAULT,4000,150000));
                plans.put(skill+"/"+step.id(),plan);
            });
        });
        return Map.copyOf(plans);
    }

    static SkillContextPlan forStep(Toolbox box) {
        return PLANS.getOrDefault(box.node.skill()+"/"+box.activeStep,
                new SkillContextPlan(List.of(),List.of(),3,false,DEFAULT));
    }
}
