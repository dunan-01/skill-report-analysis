package com.credit.agent;

import java.util.*;
import static com.credit.support.Support.*;

/** 每阶段只提交一份综合判断。首个检查编号用于审计、红线索引和断点恢复。 */
final class AnalysisPhases {
    private static final Map<String,Object> CONFIG=obj(parse(resource("rules/analysis-phases.json")));
    private record Phase(Skills.Step step,List<String> checks) {}
    private static final Map<String,List<Phase>> PLANS=load();

    private static Map<String,List<Phase>> load() {
        var plans=new HashMap<String,List<Phase>>();
        CONFIG.forEach((key,raw)->{
            var node=node(key);
            var checklist=new LinkedHashMap<String,Skills.Step>();
            Skills.checklist(node).forEach(s->checklist.put(s.id(),s));
            var phases=new ArrayList<Phase>();
            var covered=new HashSet<String>();
            var template=new LinkedHashMap<String,String>();
            if (node.strategy().riskReview()) {
                var text=resource("skills/"+node.skill()+"/assets/due-diligence-report-template.md");
                for (String section:text.split("(?m)(?=^## )"))
                    if (section.matches("(?s)^## [一二三四五六七八九十]+、.*"))
                        template.put(section.substring(3,section.indexOf('、')),section.strip());
            }
            for (Object item:arr(raw)) {
                var rule=obj(item);
                var ids=arr(rule.get("checks")).stream().map(i->"skill_step:"+i).toList();
                String title=str(rule.get("title")),task=str(rule.get("task"));
                if (ids.isEmpty() || title.isBlank() || task.isBlank() || !Set.of("checks","title","task","chapters").containsAll(rule.keySet()))
                    throw new IllegalArgumentException("缺少阶段定义或存在未知字段 "+key);
                var labels=new ArrayList<String>();
                for (String id:ids) {
                    if (!checklist.containsKey(id) || !covered.add(id)) throw new IllegalArgumentException("重复或未知检查 "+key+"/"+id);
                    labels.add(checklist.get(id).label());
                }
                var instructions=new StringBuilder(task).append("\n核查清单：").append(String.join("、",labels));
                for (Object chapter:arr(rule.get("chapters"))) {
                    String fragment=template.remove(str(chapter));
                    if (fragment==null) throw new IllegalArgumentException("模板章节缺失或重复 "+chapter);
                    instructions.append("\n以下为目标章节，按原字段组织可直接成文的分析段落，示例和占位符不能作为事实。\n").append(fragment);
                }
                if (ids.stream().anyMatch(node::core) && !node.core(ids.get(0)))
                    throw new IllegalArgumentException("核心检查必须归入核心阶段 "+key);
                phases.add(new Phase(new Skills.Step(ids.get(0),"阶段"+(phases.size()+(checklist.containsKey("skill_step:0")?0:1))+"："+title,instructions.toString()),ids));
            }
            if (!covered.equals(checklist.keySet()) || !template.isEmpty() || (checklist.containsKey("skill_step:0") && !phases.get(0).checks.equals(List.of("skill_step:0"))))
                throw new IllegalArgumentException("分析阶段未完整覆盖检查或模板 "+key);
            plans.put(key,List.copyOf(phases));
        });
        return Map.copyOf(plans);
    }

    static boolean active(Node node) {return PLANS.containsKey(node.key());}
    static List<Skills.Step> steps(Node node) {
        return active(node)?PLANS.get(node.key()).stream().map(Phase::step).toList():Skills.checklist(node);
    }
    static List<String> checks(Node node,String id) {
        return PLANS.getOrDefault(node.key(),List.of()).stream().filter(p->p.step.id().equals(id))
                .map(Phase::checks).findFirst().orElse(List.of());
    }
}
