package com.credit.agent;

import java.util.*;
import java.util.regex.Pattern;
import static com.credit.support.Support.*;

/** One resolution and one full fact check per proposed step. */
final class StepValidator {
    private static final Pattern TOOL=Pattern.compile("(?<![a-zA-Z0-9_])(?:query_|get_|calculate_)[a-zA-Z0-9_]+");
    private StepValidator() {}
    static void verify(Map<String,Object> result,Toolbox toolbox,Set<String> adjustments,List<Object> unavailableRefs) {
        toolbox.evidence.resolve(result,adjustments);
        // 仅保留已核验字段的定位信息，避免在审计事件重复写入业务原值。
        var refs = new LinkedHashSet<>(arr(result.get("evidence_refs")));
        for (var item : arr(result.get("business_facts"))) {
            var field = obj(item);
            refs.add(field.get("tool")+"/"+field.get("field"));
        }
        var accepted=new ArrayList<String>();
        var available=new HashSet<>(toolbox.availableTools());
        unavailableRefs.clear();
        for (Object item:refs) {
            String ref=str(item);
            if (ref.startsWith("user_materials/") && (!ref.equals("user_materials/text") || str(toolbox.request.materials().get("text")).isBlank()))
                throw new SkillExecution.FactMismatch("未提供用户材料 "+ref);
            var unqueried=new LinkedHashSet<String>();
            var matcher=TOOL.matcher(ref);
            while (matcher.find()) {
                String tool=matcher.group();
                if (!available.contains(tool)) throw new SkillExecution.FactMismatch("未授权工具："+tool);
                if (!toolbox.preparedData.containsKey(tool)) unqueried.add(tool);
            }
            if (unqueried.isEmpty()) {
                accepted.add(ref);
                continue;
            }
            boolean gap="not_executed".equals(result.get("status")) ||
                    ("insufficient_data".equals(result.get("status")) && has("未调用|未查询|未取得|未获取|无需|待调用|缺失",ref));
            if (!gap) throw new SkillExecution.FactMismatch("证据引用了尚未取得结果的工具："+unqueried.iterator().next());
            for (String tool:unqueried) {
                String alias=switch(tool) {
                    case "query_litigation" -> "涉诉";
                    case "query_financial_data" -> "财报|财务";
                    case "query_business_info" -> "工商";
                    case "query_equity_graph" -> "图谱";
                    case "query_invoice_data" -> "发票";
                    case "query_fund_flow" -> "资金流";
                    case "query_internal_related_flags" -> "行内关联";
                    default -> Pattern.quote(tool);
                };
                if (has("(?:"+alias+").{0,18}已.{0,8}(?:取得|获取|查询|返回)|已(?:取得|获取|查询).{0,12}(?:"+alias+")",str(result.get("summary"))))
                    throw new SkillExecution.FactMismatch("摘要声称已取得未查询来源，但证据标记缺失："+tool);
            }
            unavailableRefs.add(map("reference",ref,"tools",List.copyOf(unqueried),"state","no_result_in_current_agent",
                    "note","本智能体未取得该工具结果，不作为已查询或已核验的证据"));
        }
        result.put("evidence_refs",List.copyOf(accepted));
        SkillExecution.checkFacts(result,toolbox,adjustments);
        if (!supported(result,toolbox) && has("确认存在|确认无|已排除|无(?:任何)?(?:风险|异常)|不存在.*风险|未发现.*(?:风险|异常)|建议(?:批准|授信)|风险等级为|触发红线",
                str(result.get("summary")).replaceAll("(?:不能|无法|不足以|不代表|不得)(?:据此)?(?:认定|说明|判断)?[^，。；\\n]{0,16}(?:无风险|无异常|排除风险|触发红线)","")))
            throw new SkillExecution.FactMismatch("确定性结论缺少已核验证据，请补充依据或改为待核实");
    }

    /** Only recover individually rechecked fields, never conclusions from a rejected response. */
    static final class Retained {
        private final Map<String,Object> financial=map(),business=map();
        private final Set<String> refs=new LinkedHashSet<>();

        void collect(Toolbox box,Map<String,Object> proposal) {
            for (Object ref:arr(proposal.get("evidence_refs"))) {
                var one=map("evidence_refs",List.of(ref));
                try {
                    box.evidence.resolve(one,new LinkedHashSet<>());
                    if (arr(one.get("evidence_ids")).isEmpty()) continue;
                    SkillExecution.checkFacts(one,box);
                    for (Object path:arr(one.get("evidence_refs"))) refs.add(str(path));
                    add(one);
                } catch (IllegalArgumentException ignored) { /* unverified reference */ }
            }
            for (String type:List.of("financial_facts","business_facts")) {
                for (Object fact:arr(proposal.get(type))) {
                    var one=map(type,List.of(fact));
                    try {
                        SkillExecution.checkFacts(one,box);
                        add(one);
                    } catch (IllegalArgumentException ignored) { /* unverified value */ }
                }
            }
        }
        private void add(Map<String,Object> one) {
            for (Object item:arr(one.get("financial_facts"))) {
                var fact=obj(item);
                String path=fact.get("year")+"/"+fact.get("code");
                refs.add(path);
                financial.put(path,fact);
            }
            for (Object item:arr(one.get("business_facts"))) {
                var fact=obj(item);
                String path=fact.get("tool")+"/"+fact.get("field");
                refs.add(path);
                business.put(path,fact);
            }
        }
        void apply(Map<String,Object> result) {
            result.put("evidence_refs",List.copyOf(refs));
            result.put("financial_facts",List.copyOf(financial.values()));
            result.put("business_facts",List.copyOf(business.values()));
            if (!refs.isEmpty()) result.put("summary","本步结论待人工复核，仅保留独立核验的 "+refs.size()+" 项证据。");
        }
    }

    static boolean supported(Map<String,Object> result, Toolbox box) {
        if (!arr(result.get("financial_facts")).isEmpty() || !arr(result.get("business_facts")).isEmpty()
                || !arr(result.get("evidence_ids")).isEmpty()) return true;
        for (Object ref:arr(result.get("evidence_refs"))) {
            String path=str(ref);
            if (path.startsWith("upstream/") || path.equals("user_materials/text")
                    || box.preparedData.containsKey(path.split("/",2)[0])) return true;
        }
        return false;
    }
}
