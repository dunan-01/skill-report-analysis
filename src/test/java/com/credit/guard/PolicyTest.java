package com.credit.guard;

import com.credit.data.FinancialFacts;
import com.credit.pipeline.Workflow;
import com.credit.report.RedlineReview;
import com.credit.report.RiskLibrary;
import com.credit.support.Support;
import java.util.*;
import static com.credit.support.Support.*;

public class PolicyTest {
    static void check(boolean condition,String label){if(!condition)throw new AssertionError(label);}
    static void rejects(Runnable operation){
        try {operation.run();}catch(IllegalArgumentException expected){return;}
        throw new AssertionError("configuration should fail closed");
    }
    static Map<String,Object> item(Map<String,Object> result,String code){
        return arr(result.get("items")).stream().map(Support::obj).filter(i->code.equals(i.get("code"))).findFirst().orElseThrow();
    }
    static Map<String,Object> run(List<Object> rows,String extra,List<Object> steps){
        String report="|编号|核查结果|核查依据|\n|---|---|---|\n|D1|未触发|已核对征信与司法记录|\n"+extra;
        var snapshot=RiskLibrary.snapshot(new FinancialFacts(rows,"2025"),"2025");
        return RedlineReview.build(Map.of("due_diligence",report),"agentscope",snapshot,"2025",false,steps);
    }
    static Object amount(int year,String field,int value){
        return map("report_period",""+year,"field_code",field,"amount",value,"currency","CNY","report_scope","1");
    }
    public static void main(String[] args){
        ConfigCheck.validate(Map.of());
        String workflow=Workflow.readConfig();
        rejects(()->Workflow.parse(workflow.replace("\"profile\": \"standard\"","\"profile\": \"missing\"")));
        check(Workflow.parse(workflow.replaceFirst("\"profile\": \"standard\"","\"profile\": \"warning\"")).get(0)
                .strategy().profile()==com.credit.agent.ExecutionStrategy.Profile.WARNING,"profile is configured");
        rejects(()->ReportRules.evaluate(List.of("unknown"),"industry","","",false));
        var r=map("id","test","type","any","values",List.of("必填"),"message","缺字段","severity","warning","action","revise");
        var config=map("test",List.of(r));
        for(String action:List.of("revise","block","review","record")){
            r.put("action",action);
            var decision=ReportRules.evaluate(config,List.of("test"),"industry","内容","",false);
            check(decision.has(action) && decision.findings().get(0).severity().equals("warning"),"action independent of severity");
            check(decision.revisions().isEmpty()!=action.equals("revise"),"only revise goes to writer");
        }
        r.put("action","silent");
        rejects(()->ReportRules.evaluate(config,List.of("test"),"industry","内容","",false));
        var bad=resource("rules/risk-library.json").replace("XJ25","NO_FIELD");
        rejects(()->RiskLibrary.load(obj(parse(bad))));
        var rows=new ArrayList<Object>();
        for(int year=2023;year<=2025;year++){
            rows.add(amount(year,"XJ25",-1));
            rows.add(amount(year,"ZCFZ39",year-2020));
            for(String f:List.of("ZCFZ61","ZCFZ62","ZCFZ62_12"))rows.add(amount(year,f,0));
        }
        rows.add(amount(2025,"ZCFZ69",100));
        rows.add(amount(2025,"ZCFZ01",20));
        var review=run(rows,"",List.of());
        check("pending".equals(item(review,"D1").get("status")),"unsupported report judgment");
        check("triggered".equals(item(review,"D3").get("status")),"negative cash flow and rising debt");
        check("clear".equals(item(review,"D6").get("status")),"strict ratio boundary");
        check("pending".equals(item(run(rows,"|D3|未触发|财报未显示增长|",List.of()),"D3").get("status")),"conflict");
        rows.set(rows.size()-1,amount(2025,"ZCFZ01",21));
        var step=map("step","skill_step:8","result_status","completed","evidence_refs",List.of("query_litigation"));
        review=run(rows,"",List.of(step));
        check("clear".equals(item(review,"D1").get("status")),"semantic finding with step and report evidence");
        check("pending".equals(item(review,"D6").get("status")),"ratio alone cannot establish large borrowing");
        step.put("missing_sources",List.of("征信"));
        check("pending".equals(item(run(rows,"",List.of(step)),"D1").get("status")),"missing source");
        rows.remove(0);
        review=run(rows,"|D3|已触发|财报显示连续负值|",List.of());
        check("pending".equals(item(review,"D3").get("status")) && arr(item(review,"D3").get("missing_evidence")).contains("2023/XJ25"),"missing year");
        System.out.println("PASS configured strategy, report actions, financial and semantic risk rules");
    }
}
