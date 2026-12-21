package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.data.DataProvider;
import com.credit.agent.AgentScopeAgent;
import com.credit.agent.SkillExecution;
import com.credit.agent.Toolbox;
import com.credit.agent.Skills;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Reproduce the failed industry step: an unqueried tool is cited, and retry must explain why. */
public class StepEvidenceFeedbackTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[]args)throws Exception {
        var r=new Request("DEMO002","测试企业","2025","贷前尽调","tester","agentscope",map());
        var box=new Toolbox(node("industry"),r,DataProvider.configured(Map.of()));
        var trail=new AuditTrail(Files.createTempDirectory("evidence-feedback-"),r);
        var count=new AtomicInteger();
        String rejected=json(map("status","completed","summary","已取得企业财报数据（query_financial_data模拟数据）",
                "evidence_refs",List.of("query_financial_data（模拟数据）")));
        SkillExecution.execute(prompt->{
            int call=count.incrementAndGet();
            if(call==1){
                check(prompt.contains("工具已注册不代表已调用"),"initial prompt distinguishes registration from real evidence");
                return new AgentScopeAgent.Response(rejected,null);
            }
            if(call==2){
                check(prompt.contains("证据引用了尚未取得结果的工具：query_financial_data"),"retry includes actual validation error");
                check(prompt.contains("已取得企业财报数据"),"retry includes rejected response");
                check(prompt.contains("不能只删工具名"),"retry requires correction of unsupported claims as well as refs");
            }
            return new AgentScopeAgent.Response(json(map("status","insufficient_data","summary","仅有企业与年度参数，未提供财报材料，本步资料不足。","evidence_refs",List.of())),null);
        },node("industry"),"调查",trail.root,box,trail);
        check(count.get()==Skills.steps(node("industry")).size(),"only rejected step retried, deterministic step skipped, later steps continue");
        check(box.preparedData.isEmpty(),"no fabricated tool result or automatic prefetch");
        check(trail.after(0).stream().anyMatch(e->"limited".equals(e.get("status"))),"insufficient evidence remains an explicit business outcome");
        check(trail.after(0).stream().noneMatch(e->"failed".equals(e.get("status"))),"corrected step no longer fails investigation");
        var missingBox=new Toolbox(node("risk_evidence"),r,DataProvider.configured(Map.of()));
        var missingTrail=new AuditTrail(Files.createTempDirectory("missing-source-"),r);
        var missingCalls=new AtomicInteger();
        SkillExecution.execute(prompt->{
            missingCalls.incrementAndGet();
            return new AgentScopeAgent.Response(json(map("status","not_executed",
                    "summary","尚未取得财报数据，user_materials为空，无法执行压力测试。",
                    "evidence_refs",List.of("query_financial_data","user_materials"))),null);
        },node("risk_evidence"),"调查",missingTrail.root,missingBox,missingTrail);
        check(missingCalls.get()==Skills.steps(node("risk_evidence")).size(),"missing-source declaration does not trigger format retries");
        check(missingBox.skillStepEvents.stream().allMatch(e->!arr(obj(e).get("evidence_refs")).contains("query_financial_data")),"unqueried tool is not retained as evidence");
        check(missingBox.skillStepEvents.stream().allMatch(e->arr(obj(e).get("unavailable_refs")).size()==1),"missing tool reference retained separately in audit");
        check(missingTrail.after(0).stream().noneMatch(e->"failed".equals(e.get("status"))),"explicit not-executed outcomes continue without investigation failure");
        check(missingBox.preparedData.isEmpty(),"no fabricated tool results to bypass validation");
        var verification=new Toolbox(node("verification"),r,DataProvider.configured(Map.of()));
        var verificationTrail=new AuditTrail(Files.createTempDirectory("missing-litigation-"),r);
        SkillExecution.execute(prompt->new AgentScopeAgent.Response(json(map("status","insufficient_data",
                "summary","缺少申请材料，涉诉工具未调用，本步骤无需诉讼数据。",
                "evidence_refs",List.of("query_litigation（未调用，本次步骤无需诉讼数据）"),
                "missing_sources",List.of("用户未提供现场照片"))),null),node("verification"),"调查",verificationTrail.root,verification,verificationTrail);
        check(verification.skillStepEvents.stream().allMatch(e->arr(obj(e).get("evidence_refs")).isEmpty()),"explicit missing sources are not treated as successful evidence");
        check(verification.skillStepEvents.stream().allMatch(e->!arr(obj(e).get("missing_sources")).isEmpty()),"structured missing sources retained");
        String sys=Skills.stepSystem(node("verification"),DataProvider.configured(Map.of()));
        check(!sys.contains("# 企业信贷反欺诈评估报告")&&!sys.contains("最终交付模板"),"step system excludes report templates");
        boolean contradiction=false;
        try{SkillExecution.execute(prompt->new AgentScopeAgent.Response(json(map("status","insufficient_data",
                "summary","工商及涉诉数据已通过接口获取。","evidence_refs",List.of("query_litigation（未调用）"))),null),
                node("verification"),"调查",verificationTrail.root.resolve("contradiction"),verification,verificationTrail);}
        catch(IllegalArgumentException e){contradiction=e.getMessage().contains("摘要声称");}
        check(verification.degraded && verification.skillStepEvents.stream().allMatch(v -> !str(obj(v).get("summary")).contains("数据已通过接口获取")),"false acquisition discarded and later steps continue");
        System.out.println("PASS failed industry evidence replay, actionable correction and limited-result continuation");
    }
}
