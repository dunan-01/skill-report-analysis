package com.credit;

import static com.credit.Support.*;
import java.util.*;

/** 统一模型输入。只投影已取得的资料，不发起查询，也不修改缓存或审计原件。 */
final class ModelContext {
    private ModelContext() {}

    static Map<String, Object> tools(Toolbox box) {
        var view = map();
        var plan = SkillContextPlan.forStep(box);
        var names = new LinkedHashSet<>(plan.tools());
        names.addAll(box.preparedData.keySet());
        for (String name : names) {
            if (!box.preparedData.containsKey(name)) continue;
            var data = obj(box.preparedData.get(name));
            view.put(name,business(box,data,false));
        }
        if (Skills.onDemand(box.node.key())) fit(view,plan.budget());
        return view;
    }

    // 按完整来源降级，避免截断 JSON 或把裁剪误解为查询失败。
    static void fit(Map<String,Object> view,int limit) {
        if (json(view).length()<=limit) return;
        var order = new ArrayList<>(view.keySet());
        Collections.reverse(order);
        for (String name : order) {
            var data = obj(view.get(name));
            var keys = map();
            obj(data.get("materials")).forEach((group,value) -> {
                if (value instanceof Map) keys.put(group,obj(value).keySet());
            });
            view.put(name,map("projection","已取得，因长度省略明细，请调用工具按 field_codes 查询",
                    "availability",data.get("data_source_availability"),"fields",keys));
            if (json(view).length()<=limit) return;
            obj(view.get(name)).remove("fields");
            if (json(view).length()<=limit) return;
        }
    }

    static Map<String,Object> business(Toolbox box, Map<String,Object> data, boolean writing) {
        var view = result(data);
        var materials = new LinkedHashMap<>(obj(data.get("materials")));
        if (materials.get("financial_records") instanceof List && box.hasFinancialData()) {
            var plan = SkillContextPlan.forStep(box);
            materials.put("financial_records", writing ? box.facts().view("",List.of(),true)
                    : box.facts().view("",plan.codes(),plan.detail(),plan.years()));
            view.put("materials",materials);
        }
        return view;
    }

    static Map<String, Object> result(Map<String, Object> data) {
        var view = new LinkedHashMap<>(data);
        view.remove("query_trace");
        if (data.get("source_metadata") instanceof Map) {
            var sources = map();
            obj(data.get("source_metadata")).forEach((name, value) -> {
                var source = new LinkedHashMap<>(obj(value));
                // 各接口的规范化业务字段在 materials 或工具结果中。保留来源、口径和未解析字段。
                source.remove("raw_response");
                BusinessFacts.describe(name,source,data);
                sources.put(name, source);
            });
            view.put("source_metadata", sources);
        }
        return view;
    }

    static List<Object> steps(Toolbox box) {
        var history = new ArrayList<Object>();
        for (var event : box.skillStepEvents) {
            var step = new LinkedHashMap<>(obj(event));
            step.keySet().removeAll(List.of("artifact_ref", "duration", "parse_method", "step_focus"));
            history.add(step);
        }
        return history;
    }

    static List<Object> recentSteps(Toolbox box) {
        var history = steps(box);
        int omitted = 0;
        while (!history.isEmpty() && json(history).length()>SkillContextPlan.HISTORY-80) {
            history.remove(0);
            omitted++;
        }
        if (omitted>0) history.add(0,map("已省略早期步骤数",omitted,"说明","完整记录保留在报告阶段"));
        return history;
    }
}
