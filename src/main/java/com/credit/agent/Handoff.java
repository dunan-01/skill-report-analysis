package com.credit.agent;

import java.util.*;
import static com.credit.support.Support.*;

/** Compact handoff built from validated records, without a summarization call. */
public final class Handoff {
    private Handoff() {}

    public static String encode(String key, Agents.Result result) {
        var sources = new com.credit.report.ReportSources(result.toolbox());
        var steps = new ArrayList<Object>();
        for (Object item : result.toolbox().skillStepEvents) {
            var event = obj(item);
            if (result.limited() || sources.coreFailed()) event = sources.limitedStep(event,new LinkedHashSet<>());
            var step = map();
            for (String field : List.of("step","message","status","result_status","risk_signals","summary","summary_origin","missing_sources",
                    "validation_level","affects_delivery","requires_manual_review","evidence_refs","financial_facts","business_facts","unavailable_refs"))
                if (event.containsKey(field)) step.put(field,event.get(field));
            steps.add(step);
        }
        return json(map("version",1,"agent",key,"status",result.limited()?"limited":"succeeded",
                "requires_manual_review",result.limited(),"review_steps",result.toolbox().failedSteps(),"steps",steps,
                "data_source",sources.mode(),
                "required_tool_failures",result.toolbox().requiredToolFailures,
                "risk_snapshot", result.toolbox().node.strategy().financial()
                        ? com.credit.report.RiskLibrary.snapshot(result.toolbox().facts(),result.toolbox().request.period()):map(),
                "report_sha256",sha(result.report())));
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
            if (source.containsKey("legacy_report")) source.put("ref",ids.get(prefix+"legacy_report"));
            var steps=new ArrayList<Object>();
            for (var raw:arr(source.get("steps"))) {
                var step=new LinkedHashMap<>(obj(raw));
                String id=ids.get(prefix+step.get("step"));
                if (id!=null) step.put("ref",id);
                for (String field:List.of("evidence_refs","financial_facts","business_facts"))
                    step.remove(field);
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
