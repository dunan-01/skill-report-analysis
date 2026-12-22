package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.data.Indicators;
import com.credit.agent.Agents;
import com.credit.agent.AgentScopeAgent;
import com.credit.agent.SkillExecution;
import com.credit.agent.Toolbox;
import com.credit.agent.Skills;
import com.credit.report.Reports;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Behavioral invariants copied from the original Python contracts, including failure paths. */
public class LogicParityRegressionTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static void rejects(Runnable work,String message){boolean thrown=false;try{work.run();}catch(IllegalArgumentException expected){thrown=true;}check(thrown,message);}
    public static void main(String[] args)throws Exception{
        String document="# 业务\n保留A\n## 示例\n删除示例\n### 示例子项\n删除内部\n## 风险分析\n保留B\n```json\n{\"example\":true}\n```\n";
        String clean=Skills.analysis(document);
        check(clean.contains("保留A")&&clean.contains("保留B"),"resume business sections after internal sections");
        check(!clean.contains("删除示例")&&!clean.contains("删除内部")&&!clean.contains("example"),"omit examples and multiline code");
        check(Skills.analysis(Skills.text(node("industry"))).contains("## 输出格式"),"industry output requirements survive");
        check(Skills.analysis(Skills.text(node("due_diligence"))).contains("## 一票否决条件"),"due diligence veto requirements survive");
        check(Skills.analysis(Skills.text(node("financial"))).contains("## 数据接入"),"financial data requirements survive");
        var parsed=SkillExecution.parse("前言\n```json\n{\"status\":\"insufficient_data\",\"summary\":\"资料不足\",\"evidence_refs\":[\"用户材料\"]}\n```",null);
        check(parsed.method().equals("extracted_json")&&parsed.value().get("status").equals("insufficient_data"),"extract fenced result without changing status");
        var repaired=SkillExecution.parse("根据材料。{\"status\":\"insufficient_data\",\"summary\":\"接口标注\"未取得行业对标数据\"，无法验证。\",\"evidence_refs\":[\"用户材料\"]}",null);
        check(repaired.method().equals("json_repaired")&&str(repaired.value().get("summary")).contains("无法验证"),"repair unescaped prose quotes");
        for(String invalid:List.of("{\"status\":\"unknown\",\"summary\":\"不默认通过\"}","{\"summary\":\"缺少状态\"}","{\"status\":\"completed\",\"summary\":\"\"}","{\"status\":\"completed\",\"summary\":\"摘要\",\"evidence_refs\":[123]}","{\"status\":\"completed\",\"summary\":\"摘要\",\"extra\":true}"))rejects(()->SkillExecution.parse(invalid,null),"strict step contract");
        var r=new Request("DEMO001","示例制造股份有限公司","2024","贷前尽调","tester","agentscope",map());
        var box=new Toolbox(node("financial"),r);box.calculated=Indicators.calculate(box.rows);
        var snapshot=SkillExecution.snapshot("financial",box,r.period());
        check(snapshot.get("delivery_years").equals(List.of("2022","2023","2024")),"latest three available years at or before target");
        check(arr(snapshot.get("records")).stream().noneMatch(v->str(obj(v).get("report_period")).equals("2025")),"future raw rows excluded");
        check(!obj(snapshot.get("calculated")).containsKey("2025")&&snapshot.get("source_data")==null,"future rows cannot reenter through source snapshot");
        String preview=ReportFixtures.financial(r,box.calculated);check(preview.contains("2022年")&&preview.contains("2023年")&&preview.contains("2024年")&&!preview.contains("2025年"),"sample report three-year selection");
        check(Reports.validateFinancial(preview).isEmpty(),"sample report meets the original complete delivery contract");
        String roe=str(obj(obj(obj(box.calculated.get("2024")).get("指标")).get("净资产收益率（ROE）")).get("note"));check(roe.contains("不是扣非ROE"),"ROE caveat");
        for(Node n:NODES){if(Set.of("financial","related_party").contains(n.key()))continue;
            var genericBox=new Toolbox(n,r);
            var errors=Agents.deliveryErrors(n.key(),"普通正文",r.name(),genericBox);
            check(errors.stream().noneMatch(e->e.contains("未调用本技能数据接口")),"no mandatory bulk query for "+n.key());
            check(errors.stream().anyMatch(e->e.contains("Markdown标题"))&&errors.stream().anyMatch(e->e.contains("模拟数据")),"generic title and simulation restrictions");
            check(Agents.deliveryErrors(n.key(),"# "+r.name()+"\n\n模拟数据，依据已有材料分析",r.name(),genericBox).isEmpty(),"generic report can use supplied material without querying");
        }
        Path root=Files.createTempDirectory("credit-step-parity-");
        var generic=new Toolbox(node("industry"),r);var trail=new AuditTrail(root.resolve("retry"),r);AtomicInteger calls=new AtomicInteger();
        AgentScopeAgent.prepareRequiredData(generic,trail);
        SkillExecution.execute(prompt->{int count=calls.incrementAndGet();return new AgentScopeAgent.Response(count==1?"没有JSON":"",count==1?null:map("status","insufficient_data","summary","缺少可确认的行业资料，无法评估竞争地位","evidence_refs",List.of()));},node("industry"),"task",root.resolve("retry"),generic,trail);
        check(calls.get()==Skills.steps(node("industry")).size(),"exactly one format retry, completed steps and deterministic step are not rerun");
        check(generic.skillStepEvents.size()==Skills.steps(node("industry")).size()&&generic.skillStepEvents.stream().allMatch(v->
                "java_rule".equals(obj(v).get("summary_origin")) ? "succeeded".equals(obj(v).get("status")) : "limited".equals(obj(v).get("status"))),"limited is a valid business outcome and step 0 is deterministic");
        AtomicInteger failedCalls=new AtomicInteger();boolean failed=false;
        try{SkillExecution.execute(prompt->{failedCalls.incrementAndGet();return new AgentScopeAgent.Response("无效",null);},node("industry"),"task",root.resolve("fail"),generic,new AuditTrail(root.resolve("fail"),r));}catch(IllegalArgumentException expected){failed=true;}
        check(!failed && generic.degraded && failedCalls.get()==2*(Skills.steps(node("industry")).size()-1)
                && generic.skillStepEvents.stream().allMatch(e -> "java_rule".equals(obj(e).get("summary_origin"))
                    ? "succeeded".equals(obj(e).get("status")) : "system_limited".equals(obj(e).get("summary_origin"))),"two format failures discard conclusions and continue remaining steps");
        var cancelledTrail=new AuditTrail(root.resolve("cancel"),r);boolean cancelled=false;
        try{SkillExecution.execute(prompt->{throw new InterruptedException();},node("industry"),"task",root.resolve("cancel"),generic,cancelledTrail);}catch(InterruptedException expected){cancelled=true;}
        check(cancelled&&cancelledTrail.after(0).stream().anyMatch(e->e.get("status").equals("cancelled"))&&cancelledTrail.after(0).stream().noneMatch(e->e.get("status").equals("failed")),"cancellation is not a parse failure");
        var emptyFinancial=new Toolbox(node("financial"),r,map("company",map("company_id",r.companyId()),"records",List.of()));
        var emptyTrail=new AuditTrail(root.resolve("empty-financial"),r);boolean noData=false;
        try{AgentScopeAgent.prepareData(emptyFinancial,emptyTrail);}catch(java.io.IOException expected){noData=true;}
        check(noData&&emptyFinancial.successfulTools.isEmpty(),"no-data response cannot unlock analysis");
        check(emptyTrail.after(0).stream().anyMatch(e->e.get("status").equals("failed"))&&emptyTrail.after(0).stream().noneMatch(e->e.get("status").equals("succeeded")),"no-data query stays failed in the audit");
        var broken=new Toolbox(node("industry"),r);broken.activeStep="skill_step:0";
        var brokenTrail=new AuditTrail(root.resolve("broken-source"),r);boolean sourceError=false;
        try{AgentScopeAgent.executeTool(broken,brokenTrail,"query_litigation",map(),broken.activeStep,"agent_tool");}catch(IllegalArgumentException expected){sourceError=true;}
        check(sourceError&&broken.successfulTools.isEmpty()&&brokenTrail.after(0).stream().anyMatch(e->e.get("status").equals("failed")),"out-of-skill source call is rejected and audited");
        var settings=new AgentScopeAgent.Settings("http://127.0.0.1:1/v1","test","test",false);
        var analyst=new AgentScopeAgent(settings,generic,trail,"分析系统提示");
        var writer=analyst.reportWriter(settings,generic,trail,SkillExecution.writerSystem("industry"));
        check(analyst.model==writer.model&&analyst.delegate.getStateStore()!=writer.delegate.getStateStore()&&!analyst.context.equals(writer.context),"same model, isolated writer state and session");
        System.out.println("PASS "+checks+" Python behavior parity assertions");
    }
}
