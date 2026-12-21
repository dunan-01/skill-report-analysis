package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.data.DataProvider;
import com.credit.data.BusinessFacts;
import com.credit.data.FinancialFacts;
import com.credit.agent.AgentScopeAgent;
import com.credit.agent.SkillExecution;
import com.credit.agent.Toolbox;
import com.credit.agent.ModelContext;
import com.credit.agent.Skills;
import com.credit.agent.SkillContextPlan;

import java.util.*;
import java.nio.file.Files;
import static com.credit.support.Support.*;

public class EvidenceGuardTest {
    static void check(boolean ok,String name) { if (!ok) throw new AssertionError(name); }
    static void reject(Toolbox box,Map<String,Object> result) {
        try { SkillExecution.checkFacts(result,box); }
        catch (SkillExecution.FactMismatch expected) { return; }
        throw new AssertionError("expected rejection "+result);
    }
    static Map<String,Object> row(String year,int value,String scope) {
        return map("report_period",year,"report_type","4","field_code","SY02","amount",value,
                "report_scope",scope,"currency","CNY");
    }
    public static void main(String[] args) throws Exception {
        var req = new Request("DEMO001","模拟测试企业","2025","贷前尽调","tester","agentscope",map());
        var box = new Toolbox(node("risk_evidence"),req,DataProvider.configured(Map.of()));
        box.activeStep = "skill_step:5";
        check(SkillContextPlan.forStep(box).detail(),"declarative step focus");
        var now = row("2025",120000,"1");
        var prior = row("2024",100000,"1");
        var zero = row("2025",0,"1"); zero.put("field_code","SY30");
        box.preparedData.put("query_financial_data",map("materials",map("financial_records",List.of(prior,now,zero))));
        var growth = box.facts().growth("2025","SY02");
        check(((Number)growth.get("值")).doubleValue()==20,"revenue YoY");
        for (var base : List.of(row("2024",0,"1"),row("2024",100,"2"),row("2023",100,"1")))
            check(!new FinancialFacts(List.of(base,now),"2025").growth("2025","SY02").containsKey("值"),"invalid base");
        for (String text : List.of("营业收入无法获取，缺少财务资料","缺少营业收入","净利润未取得","营收为12万元","营业收入（SY02）无法取得","2024年营业收入未提供"))
            reject(box,map("summary",text));
        for (String text : List.of("2023年营业收入缺失","2023年缺少营业收入","缺少营业收入明细","预测营业收入为20万元","净利润增长率未取得","并非缺少净利润"))
            SkillExecution.checkFacts(map("summary",text),box);
        var facts = List.of(map("year","2025","code","SY02","amount",120000));
        SkillExecution.checkFacts(map("summary","2025年营业收入为12万元","financial_facts",facts),box);
        reject(box,map("summary","营业收入为13万元","financial_facts",facts));
        reject(box,map("missing_sources",List.of("营业收入")));
        var trail = new AuditTrail(Files.createTempDirectory("evidence-"),req);
        SkillExecution.execute(prompt -> new AgentScopeAgent.Response(json(map("status","completed",
                "summary",prompt.contains("上次结果未通过校验") ? "已核对" : "营业收入无法获取")),null),
                box.node,"调查",trail.root,box,trail);
        check(box.skillStepEvents.stream().allMatch(e -> "已核对".equals(obj(e).get("summary"))),"correction reached model");

        var due = new Toolbox(node("due_diligence"),req,DataProvider.configured(Map.of()));
        due.activeStep = "skill_step:2";
        check("not_queried".equals(BusinessFacts.availability(due).get("query_business_info")),"lazy tool");
        var selected = due.call("query_business_info",map("field_codes",List.of("industry","unknown_field")));
        check("missing".equals(obj(obj(selected.get("selected_fields")).get("unknown_field")).get("status")),"absent field");
        check(!obj(obj(selected.get("selected_fields")).get("industry")).isEmpty(),"single field");
        var raw = json(due.preparedData);
        var projected = json(ModelContext.tools(due));
        check(projected.contains("field_exceptions") && !projected.contains("raw_response") && raw.equals(json(due.preparedData)),"non-destructive");
        var fields = map("executed_case_count",0,"other",null,"cases",List.of());
        check(BusinessFacts.status(fields,"other").equals("null") && BusinessFacts.status(fields,"cases").equals("empty"),"empty vs null");
        due.preparedData.put("query_litigation",map("materials",map("litigation_metrics",fields),
                "source_metadata",map("fahai_litigation",map("status","available"))));
        reject(due,map("missing_sources",List.of("query_litigation/executed_case_count")));
        reject(due,map("evidence_refs",List.of("query_litigation/unknown")));
        SkillExecution.checkFacts(map("evidence_refs",List.of("query_litigation/executed_case_count")),due);
        var ids=obj(obj(ModelContext.tools(due).get("query_litigation")).get("evidence_ids"));
        String id=str(ids.get("query_litigation/executed_case_count"));
        check(!id.isBlank() && ids.size()==1,"only available zero gets ID, no null or empty");
        var evidenceTrail=new AuditTrail(Files.createTempDirectory("evidence-ids-"),req);
        SkillExecution.execute(prompt -> new AgentScopeAgent.Response(json(map("status","completed","summary","已核对",
                "evidence_refs",List.of(prompt.contains("上次结果未通过校验") ? id : "E000000000000"))),null),
                due.node,"调查",evidenceTrail.root,due,evidenceTrail);
        check(evidenceTrail.after(0).stream().anyMatch(e->"retrying".equals(e.get("status"))),"invalid evidence ID rejected");
        check(!due.degraded && due.skillStepEvents.stream().filter(e->!"java_rule".equals(obj(e).get("summary_origin")))
                .allMatch(e->"0".equals(obj(arr(obj(e).get("business_facts")).get(0)).get("value"))),
                "zero value resolved from ID despite missing model facts");
        String annualId=str(obj(obj(ModelContext.tools(box).get("query_financial_data")).get("evidence_ids")).get("2025/SY02"));
        var annualTrail=new AuditTrail(Files.createTempDirectory("annual-ids-"),req);
        SkillExecution.execute(prompt -> new AgentScopeAgent.Response(json(map("status","completed","summary","2025年营业收入为12万元",
                "evidence_refs",List.of(annualId))),null),box.node,"调查",annualTrail.root,box,annualTrail);
        check(!box.degraded && box.skillStepEvents.stream().allMatch(e->arr(obj(e).get("financial_facts")).size()==1),
                "annual evidence restored from ID and verified");
        var overflow = map("status","completed","summary","格式异常",
                "evidence_refs",java.util.stream.IntStream.range(0,41).mapToObj(i -> "field/"+i).toList());
        var overflowTrail = new AuditTrail(Files.createTempDirectory("overflow-"),req);
        SkillExecution.execute(prompt -> new AgentScopeAgent.Response(json(overflow),null),
                box.node,"调查",overflowTrail.root,box,overflowTrail);
        check(box.degraded && box.skillStepEvents.size()==Skills.steps(box.node).size()
                && box.skillStepEvents.stream().allMatch(v->"system_limited".equals(obj(v).get("summary_origin"))),
                "oversized evidence discarded and every subsequent step attempted");
        check(Files.isRegularFile(overflowTrail.root.resolve("skill_step_1.validation.json")),"validation diagnosis saved");
        var claim = map("tool","query_litigation","field","executed_case_count","value","0");
        var evidence = map("status","completed","summary","被执行案件数为零","business_facts",List.of(claim));
        SkillExecution.checkFacts(SkillExecution.parse(json(evidence),null).value(),due);
        claim.put("value","1");
        reject(due,evidence);
        var warning = new Toolbox(node("enterprise_warning"),req,DataProvider.configured(Map.of()));
        AgentScopeAgent.prepareRequiredData(warning,new AuditTrail(Files.createTempDirectory("semantics-"),req));
        warning.activeStep="skill_step:1";
        check(warning.preparedData.size()==7,"seven tools");
        for (var data : warning.preparedData.values()) {
            var view = ModelContext.business(warning,obj(data),false);
            obj(view.get("source_metadata")).forEach((endpoint,metadata) -> {
                if (!endpoint.equals("financial_info"))
                    check(!BusinessFacts.fields(view,endpoint).isEmpty() && obj(metadata).containsKey("field_exceptions"),endpoint);
            });
        }
        check(json(ModelContext.tools(warning)).length()<=SkillContextPlan.forStep(warning).budget(),"seven source budget");
        var big = map("priority",map("materials",map("small","keep")),"extra",map("materials",map("big","a".repeat(20000))));
        ModelContext.fit(big,4000);
        check(json(big).length()<=4000 && json(big).contains("keep") && json(big).contains("projection"),"context budget");
        due.skillStepEvents.clear();
        for(int i=0;i<30;i++) due.skillStepEvents.add(map("summary","a".repeat(400),"id",i));
        check(json(ModelContext.recentSteps(due)).length()<=SkillContextPlan.HISTORY && ModelContext.steps(due).size()==30,"history");
        System.out.println("PASS step plans, semantic fields, evidence repair, growth and context limits");
    }
}
