package com.credit;

import com.credit.agent.*;
import com.credit.support.AuditTrail;
import java.nio.file.*;
import java.util.*;
import static com.credit.support.Support.*;

public class StepToleranceTest {
    static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        var request = new Request("DEMO001","测试企业","2025","贷前尽调","tester","agentscope",map());
        var box = new Toolbox(node("related_party"),request);
        var trail = new AuditTrail(Files.createTempDirectory("tolerance-"),request);
        AgentScopeAgent.prepareData(box,trail);
        String ref = "get_related_party_list/related_parties";
        String id = str(obj(obj(ModelContext.tools(box).get("get_related_party_list")).get("evidence_ids")).get(ref));
        check(!id.isEmpty(),"test fixture must expose evidence");
        var summary = "资料待补。".repeat(120);
        SkillExecution.execute(prompt -> {
            var response = map("step",box.activeStep,"status","insufficient_data","summary",summary,
                    "result_status","insufficient_data","summary_origin","model_reported",
                    "evidence_refs",List.of(id+"（清单）",ref+"("+id+")"),"risk_signals",List.of("未证实的线索"));
            return new AgentScopeAgent.Response(json(response),box.activeStep.endsWith("1") ? response : null);
        },box.node,"调查",trail.root,box,trail);
        check(trail.events.stream().noneMatch(e -> "retrying".equals(e.get("status"))),"format fixes need no model retry");
        for (var raw : box.skillStepEvents) {
            var e = obj(raw);
            check(summary.equals(e.get("summary")) && "limited".equals(e.get("status")),"preserve whole limited result");
            check(arr(e.get("evidence_refs")).equals(List.of(ref)) && arr(e.get("evidence_ids")).equals(List.of(id)),"verified ID only");
            check(arr(e.get("risk_signals")).isEmpty() && arr(e.get("adjustments")).size()==7 && arr(e.get("adjustments")).contains("evidence_refs_deduplicated"),"isolate signals and audit");
        }
        for (int run=0;run<2;run++) {
            final int offset=run*2;
            var retryTrail = new AuditTrail(Files.createTempDirectory("strict-"),request);
            SkillExecution.execute(prompt -> {
                boolean retry = prompt.contains("上次结果未通过校验");
                var response = map("status","completed","summary","核对清单","evidence_refs",List.of(id),"risk_signals",List.of("待复核"));
                if (!retry) switch ("skill_step:"+(offset+Integer.parseInt(box.activeStep.split(":")[1]))) {
                    case "skill_step:1" -> response.put("evidence_refs",List.of("E000000000000（清单）"));
                    case "skill_step:2" -> response.put("evidence_refs",List.of("get_transaction_flows/transactions（"+id+"）"));
                    case "skill_step:3" -> response.put("step","skill_step:2");
                    case "skill_step:4" -> response.put("summary","字".repeat(4001));
                }
                if (retry && offset==2 && box.activeStep.endsWith("2")) check(prompt.contains("实际4001字"),"specific retry feedback");
                return new AgentScopeAgent.Response(json(response),null);
            },box.node,"调查",retryTrail.root,box,retryTrail);
            check(retryTrail.events.stream().filter(e -> "retrying".equals(e.get("status"))).count()==2,"hard mismatches rejected");
            check(box.skillStepEvents.stream().allMatch(e -> arr(obj(e).get("risk_signals")).equals(List.of("待复核"))),"eligible signals preserved");
        }
        var finance = new Toolbox(node("risk_evidence"),request);
        finance.preparedData.put("query_financial_data",map("materials",map("financial_records",
                List.of(EvidenceGuardTest.row("2025",120000,"1")))));
        var longClaim = SkillExecution.parse(json(map("status","completed","summary","字".repeat(1300)+"2025年营业收入为99万元")),null);
        EvidenceGuardTest.reject(finance,longClaim.value());
        System.out.println("PASS local step corrections, risk isolation, evidence integrity and long-summary amount checks");
    }

}
