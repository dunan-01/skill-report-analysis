package com.credit.agent;
import com.credit.support.Support;
import java.util.*;
import static com.credit.support.Support.*;

/** 标题随 Skill 定义匹配，调整步骤顺序不会改变取数范围。仅决定已查询资料的投影。 */
public record SkillContextPlan(List<String> tools, List<String> codes, int years, boolean detail, int budget,
                               List<String> references, Map<String,Set<String>> fieldsByTool) {
    private static final Map<String,Object> CONFIG = obj(parse(resource("skill-context.json")));
    public static final int HISTORY = limit(CONFIG, "history_budget_chars", 6000, 500, 50000);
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
            var steps = Skills.checklist(node);
            obj(rules).forEach((title,value) -> {
                var step = steps.stream().filter(s -> s.label().endsWith("："+title)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("未找到配置步骤 "+skill+"/"+title));
                var rule = obj(value);
                var fields = new LinkedHashMap<String,Set<String>>();
                for (String group:names(rule,"field_groups")) {
                    var spec = obj(obj(CONFIG.get("field_groups")).get(group));
                    fields.computeIfAbsent(str(spec.get("tool")),ignored -> new LinkedHashSet<>())
                            .addAll(names(spec,"fields"));
                }
                var plan = new SkillContextPlan(names(rule,"tools"),names(rule,"codes"),
                        limit(rule,"years",3,1,10),Boolean.TRUE.equals(rule.get("detail")),
                        limit(rule,"budget_chars",DEFAULT,4000,150000),
                        rule.containsKey("references") ? names(rule,"references") : Skills.defaultReferences(skill),
                        Map.copyOf(fields));
                plans.put(skill+"/"+step.id(),plan);
            });
        });
        return Map.copyOf(plans);
    }

    public static SkillContextPlan forStep(Toolbox box) {
        if (box.stepPlan!=null) return box.stepPlan;
        return lookup(box.node.skill(),box.activeStep);
    }

    private static SkillContextPlan lookup(String skill,String id) {
        var plan = PLANS.get(skill+"/"+id);
        return plan!=null ? plan : new SkillContextPlan(List.of(),List.of(),3,false,DEFAULT,
                Skills.defaultReferences(skill),Map.of());
    }

    // 合并检查取各成员所需资料的并集。单步修正时重新使用该步自己的计划。
    static SkillContextPlan batch(String skill,List<String> ids) {
        var tools=new LinkedHashSet<String>();
        var refs=new LinkedHashSet<String>();
        var fields=new LinkedHashMap<String,Set<String>>();
        var entire=new HashSet<String>();
        var codes=new LinkedHashSet<String>();
        int years=0,budget=0;
        boolean detail=false, allCodes=false, allTools=false;
        for(String id:ids) {
            var p=lookup(skill,id);
            tools.addAll(p.tools);
            refs.addAll(p.references);
            for (String tool:p.tools) {
                if (!p.fieldsByTool.containsKey(tool)) entire.add(tool);
                else fields.computeIfAbsent(tool,ignored -> new LinkedHashSet<>()).addAll(p.fieldsByTool.get(tool));
            }
            codes.addAll(p.codes);
            allTools |= p.tools.isEmpty();
            allCodes |= p.codes.isEmpty() && (p.tools.isEmpty() || p.tools.contains("query_financial_data"));
            years=Math.max(years,p.years);
            budget=Math.max(budget,p.budget);
            detail |= p.detail;
        }
        fields.keySet().removeAll(entire);
        return new SkillContextPlan(allTools?List.of():List.copyOf(tools),allCodes?List.of():List.copyOf(codes),
                years,detail,budget,List.copyOf(refs),allTools?Map.of():Map.copyOf(fields));
    }

    public String referenceText(String skill) {
        var text=new StringBuilder();
        int perFile=12000/Math.max(1,references.size());
        for(String ref:references) {
            text.append("\n【本步规则参考 ").append(ref).append("】\n");
            var rules=Skills.reference(skill,ref);
            if (rules.length()<=perFile) text.append(rules);
            else {
                int remaining=perFile;
                for (String line:rules.lines().toList()) {
                    if (line.isBlank() || line.length()+1>remaining) continue;
                    text.append(line).append('\n');
                    remaining-=line.length()+1;
                }
                text.append("（以上为参考节选，未列出不代表不存在。）");
            }
        }
        return text.toString();
    }
}
