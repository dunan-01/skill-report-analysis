package com.credit.agent;

import java.util.*;
import static com.credit.support.Support.*;

/** Compact handoff built from validated records, without a summarization call. */
public final class Handoff {
    private Handoff() {}

    static List<Object> riskItems(Collection<?> steps) {
        var items=new ArrayList<Object>();
        var seen=new HashSet<String>();
        for (var raw:steps) {
            var step=obj(raw);
            if ("validated_report".equals(step.get("summary_origin"))) {
                DirectReport.collectRisks(step,items,seen);
                continue;
            }
            var refs=arr(step.get("evidence_refs"));
            if (!"model_reported".equals(step.get("summary_origin")) ||
                    !"completed".equals(step.get("result_status")) || refs.isEmpty()) continue;
            for (Object signal:arr(step.get("risk_signals"))) {
                String text=str(signal).strip();
                if(text.isBlank() || text.contains("暂不采用") || !seen.add(step.get("step")+" "+text)) continue;
                items.add(map("step",step.get("step"),"statement",text,"status","待复核线索",
                        "evidence_refs",refs,"missing_sources",arr(step.get("missing_sources"))));
            }
        }
        return items;
    }

    public static String encode(String key, Agents.Result result) {
        var sources = new com.credit.report.ReportSources(result.toolbox());
        var steps = new ArrayList<Object>();
        for (Object item : result.toolbox().skillStepEvents) {
            var event = obj(item);
            if (result.limited() || sources.coreFailed()) event = sources.limitedStep(event,new LinkedHashSet<>());
            var step = map();
            for (String field : List.of("step","covered_checks","message","status","result_status","risk_signals","summary","summary_origin","missing_sources",
                    "validation_level","affects_delivery","requires_manual_review","evidence_refs","financial_facts","business_facts","unavailable_refs"))
                if (event.containsKey(field)) step.put(field,event.get(field));
            steps.add(step);
        }
        if (result.toolbox().node.strategy().direct() && !result.limited())
            DirectReport.addSections(result.report(),steps);
        var output=map("version",1,"agent",key,"status",result.limited()?"limited":"succeeded",
                "requires_manual_review",result.limited(),"review_steps",result.toolbox().failedSteps(),"steps",steps,
                "risk_items",riskItems(steps),"data_source",sources.mode(),
                "required_tool_failures",result.toolbox().requiredToolFailures,
                "risk_snapshot", result.toolbox().node.strategy().financial()
                        ? com.credit.report.RiskLibrary.snapshot(result.toolbox().facts(),result.toolbox().request.period()):map(),
                "report_sha256",sha(result.report()));
        if(result.toolbox().node.strategy().financial() && result.toolbox().hasFinancialData()) {
            var box=result.toolbox();
            output.put("financial_checks",FinancialTables.checks(box));
            var facts=new ArrayList<Object>();
            for (String year:box.facts().calculated().keySet()) {
                for (String code:List.of("SY02","SY30","SY31","XJ25","XJ32","ANNEX07","ZCFZ01","ZCFZ06","ZCFZ15","ZCFZ39","ZCFZ69")) {
                    var value=box.facts().amount(year,code);
                    if (value!=null) facts.add(map("report_period",year,"field_code",code,"amount",value.toPlainString()));
                }
            }
            output.put("verified_amounts",facts);
        }
        return json(output);
    }

    public static Map<String,Object> decode(Map<String,String> inputs) {
        var decoded = map();
        inputs.forEach((key,value) -> {
            var item = obj(parse(value));
            if (!key.equals(item.get("agent")) || !Integer.valueOf(1).equals(item.get("version")))
                throw new IllegalArgumentException("上游结构化结果无效："+key);
            decoded.put(key,item);
        });
        return decoded;
    }

    // Only the model view is compacted. Delivery, audit and checkpoint use the full record.
    static Map<String,Object> stepView(Map<String,Object> inputs,EvidenceIndex evidence) {
        var ids=new HashMap<String,String>();
        evidence.upstreamIds().forEach((id,path)->ids.put(path,id));
        var view=map();
        inputs.forEach((key,value)->{
            var source=new LinkedHashMap<>(obj(value));
            String prefix="upstream/"+key+"/";
            source.remove("report_sha256");
            source.remove("risk_snapshot");
            source.remove("financial_checks");
            source.remove("verified_amounts");
            var risks=new ArrayList<Object>();
            for (var item:arr(source.get("risk_items"))) {
                var risk=obj(item);
                String ref=ids.get(prefix+risk.get("step"));
                if(ref!=null) risks.add(map("ref",ref,"statement",risk.get("statement"),"status",risk.get("status"),"basis",risk.get("basis")));
            }
            source.put("risk_items",risks);
            if (source.containsKey("legacy_report")) source.put("ref",ids.get(prefix+"legacy_report"));
            var steps=new ArrayList<Object>();
            for (var raw:arr(source.get("steps"))) {
                var step=new LinkedHashMap<>(obj(raw));
                String id=ids.get(prefix+step.get("step"));
                if (id!=null) step.put("ref",id);
                for (String field:List.of("evidence_refs","financial_facts","business_facts"))
                    step.remove(field);
                if (id!=null && risks.stream().anyMatch(r->id.equals(obj(r).get("ref")))) step.remove("risk_signals");
                steps.add(step);
            }
            source.put("steps",steps);
            view.put(key,source);
        });
        return view;
    }

    public static String legacy(String key, String report, boolean limited) {
        return json(map("version",1,"agent",key,"status",limited?"limited":"succeeded",
                "requires_manual_review",limited,"legacy_report",report,"report_sha256",sha(report)));
    }
}
