package com.credit.agent;
import com.credit.support.Support;
import com.credit.data.BusinessFacts;
import static com.credit.support.Support.*;
import java.util.*;

/** 统一模型输入。只投影已取得的资料，不发起查询，也不修改缓存或审计原件。 */
public final class ModelContext {
    private ModelContext() {}

    public static Map<String, Object> tools(Toolbox box) {
        var view = map();
        var plan = SkillContextPlan.forStep(box);
        box.suppliedTools.clear();
        var names = new LinkedHashSet<>(plan.tools());
        names.addAll(box.preparedData.keySet());
        names.retainAll(box.availableTools());
        for (String name : names) {
            if (!box.preparedData.containsKey(name)) continue;
            var data = obj(box.preparedData.get(name));
            // 小型补充结果保留，其他非优先来源只在工具清单和可用状态中出现。
            if (!plan.tools().isEmpty() && !plan.tools().contains(name)
                    && (!box.node.onDemand() || json(data).length()>1000)) continue;
            var item = business(box,data,false);
            if (plan.fieldsByTool().containsKey(name))
                selectFields(item,plan.fieldsByTool().get(name));
            box.evidence.annotate(box,name,item);
            if (!box.node.onDemand()) compactTables(item);
            view.put(name,item);
        }
        if (json(view).length()>plan.budget()) {
            fit(view,plan.budget(),box.node.onDemand());
            box.evidence.retainVisible(view);
        }
        // 仅隐藏当前提示中完整呈现的成功预加载结果。授权清单、快照及其他步骤不变。
        if (!box.node.onDemand() && box.activeStep!=null) view.forEach((name,raw) -> {
            var item=obj(raw);
            if (box.successfulTools.contains(name) && "success".equals(item.get("status"))
                    && !item.containsKey("projection") && !item.containsKey("omitted_fields"))
                box.suppliedTools.add(name);
        });
        return view;
    }

    static Map<String,Object> stepTools(Toolbox box) {
        var view=tools(box);
        view.values().forEach(item->box.evidence.shorten(obj(item)));
        return view;
    }

    private static void selectFields(Map<String,Object> item,Set<String> fields) {
        var sources=obj(item.get("source_metadata"));
        if (sources.size()!=1) return;
        var endpoint=sources.keySet().iterator().next();
        String group=BusinessFacts.GROUPS.get(endpoint);
        if (group==null) return;
        var materials=new LinkedHashMap<>(obj(item.get("materials")));
        var selectedFields=new LinkedHashMap<>(obj(materials.get(group)));
        if (selectedFields.isEmpty()) return;
        selectedFields.keySet().retainAll(fields);
        materials.put(group,selectedFields);
        item.put("materials",materials);
        var source=obj(sources.get(endpoint));
        var labels=new LinkedHashMap<>(obj(source.get("field_descriptions")));
        labels.keySet().retainAll(fields);
        source.put("field_descriptions",labels);
        var exceptions=map();
        obj(source.get("field_exceptions")).forEach((status,keys) -> {
            var selected=arr(keys).stream().filter(fields::contains).toList();
            if (!selected.isEmpty()) exceptions.put(status,selected);
        });
        source.put("field_exceptions",exceptions);
        item.put("omitted_fields","仅展示本步字段，其他字段按代码补查");
    }

    // 同列记录改为列名和行数组。证据先按原字段生成，不丢弃零值、空值、单位及来源。
    private static Object table(List<?> rows) {
        if (rows.isEmpty()) return rows;
        var columns=obj(rows.get(0)).keySet();
        if (columns.isEmpty() || rows.stream().anyMatch(row -> !columns.equals(obj(row).keySet()))) return rows;
        return map("columns",List.copyOf(columns),"rows",rows.stream()
                .map(row -> columns.stream().map(obj(row)::get).toList()).toList());
    }

    private static void compactTables(Map<String,Object> view) {
        if (view.get("raw_fields") instanceof List<?> rows) view.put("raw_fields",table(rows));
        if (!(view.get("indicators") instanceof Map)) return;
        var years=map();
        obj(view.get("indicators")).forEach((year,data) -> {
            var annual=new LinkedHashMap<>(obj(data));
            var metrics=obj(annual.get("指标"));
            if (!metrics.isEmpty()) {
                var rows=new ArrayList<Object>();
                if (metrics.values().stream().allMatch(v -> v instanceof Map && !obj(v).containsKey("名称"))) {
                    metrics.forEach((key,metric) -> {
                        var row=map("名称",key);
                        row.putAll(obj(metric));
                        rows.add(row);
                    });
                    annual.put("指标",table(rows));
                }
            }
            years.put(year,annual);
        });
        view.put("indicators",years);
    }

    // 按完整来源降级，避免截断 JSON 或把裁剪误解为查询失败。
    public static void fit(Map<String,Object> view,int limit) {
        fit(view,limit,true);
    }

    private static void fit(Map<String,Object> view,int limit,boolean onDemand) {
        if (json(view).length()<=limit) return;
        var order = new ArrayList<>(view.keySet());
        Collections.reverse(order);
        for (String name : order) {
            var data = obj(view.get(name));
            var keys = map();
            obj(data.get("materials")).forEach((group,value) -> {
                if (value instanceof Map) keys.put(group,obj(value).keySet());
            });
            view.put(name,map("projection",onDemand ? "已取得，因长度省略明细，请调用工具按 field_codes 查询" : "已预加载，因长度省略，按需调用对应工具获取完整结果",
                    "availability",data.get("data_source_availability"),"fields",keys));
            if (json(view).length()<=limit) return;
            obj(view.get(name)).remove("fields");
            if (json(view).length()<=limit) return;
        }
    }

    public static Map<String,Object> business(Toolbox box, Map<String,Object> data, boolean writing) {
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

    public static Map<String, Object> result(Map<String, Object> data) {
        var view = new LinkedHashMap<>(data);
        view.remove("query_trace");
        if (data.get("source_metadata") instanceof Map) {
            var sources = map();
            obj(data.get("source_metadata")).forEach((name, value) -> {
                var source = new LinkedHashMap<>(obj(value));
                // 各接口的规范化业务字段在 materials 或工具结果中。保留来源、口径和未解析字段。
                source.remove("raw_response");
                // 可用性工具没有业务字段，不能根据字典把全部字段标记为缺失。
                if (data.containsKey("data_sources") && !data.containsKey("materials"))
                    source.remove("field_descriptions");
                else BusinessFacts.describe(name,source,data);
                sources.put(name, source);
            });
            view.put("source_metadata", sources);
        }
        return view;
    }

    public static List<Object> steps(Toolbox box) {
        var history = new ArrayList<Object>();
        for (var event : box.skillStepEvents) {
            var step = new LinkedHashMap<>(obj(event));
            step.keySet().removeAll(List.of("artifact_ref", "duration", "parse_method", "step_focus", "adjustments","blocking_errors","correction_mode","warnings"));
            history.add(step);
        }
        return history;
    }

    public static List<Object> recentSteps(Toolbox box) {
        var history = steps(box);
        for (Object raw : history) {
            var step = obj(raw);
            step.put("evidence_ids",box.evidence.historyIds(arr(step.get("evidence_ids"))));
            String summary = str(step.get("summary"));
            if (summary.codePointCount(0,summary.length())<=StepPolicy.HISTORY) continue;
            // Only shorten history for later checks. Never truncate a number or its qualification.
            int end = summary.offsetByCodePoints(0,StepPolicy.HISTORY*9/10);
            int boundary = Math.max(summary.lastIndexOf('。',end),summary.lastIndexOf('\n',end));
            step.put("summary",summary.substring(0,boundary+1)+"【长摘要已省略部分内容，须回查原始证据，不可据此排除风险】");
        }
        int omitted = 0;
        while (!history.isEmpty() && json(history).length()>SkillContextPlan.HISTORY-80) {
            history.remove(0);
            omitted++;
        }
        if (omitted>0) history.add(0,map("已省略早期步骤数",omitted,"说明","完整记录保留在报告阶段"));
        return history;
    }
}
