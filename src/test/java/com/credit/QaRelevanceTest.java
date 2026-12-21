package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.library.InvestigationQa;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;

/** Questions must retrieve and visibly answer their own subject, even when the model is down. */
public class QaRelevanceTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static void approved(Path root,String agent,String text){
        write(root.resolve("diagnostics/"+agent+"/attempt_1.normalized.md"),text);
        write(root.resolve("diagnostics/"+agent+"/attempt_1.validation.json"),json(map("errors",List.of())));
    }
    public static void main(String[]args)throws Exception {
        var root=Files.createTempDirectory("credit-qa-relevance-");
        var request=new Request("DEMO001","问答相关性企业","2025","贷前尽调","tester","agentscope",map());
        var trail=new AuditTrail(root,request);var qa=new InvestigationQa(trail.id,request,trail);
        approved(root,"industry","# 行业分析\n\n行业主要风险是市场价格下滑与需求波动。\n\n行业统计资料未取得，需要补充细分行业市场材料。\n");
        approved(root,"financial","# 财务分析\n\n现金流不足导致偿债风险上升。\n\n| 预警指标 | 当前状态 | 风险等级 | 说明 |\n\n银行流水及审计报告未提供。\n");
        approved(root,"due_diligence","# 尽调报告\n\n客户集中风险需要关注。\n\n征信报告、合同发票缺失，无法完成交叉验证。\n");
        approved(root,"equity","# 空表\n\n| 未提供 | 未提供 | 未提供 | 未提供 |\n| 2021 | 数据缺失 | 数据缺失 |\n");
        approved(root,"risk_evidence","# 风险逆向思维链\n\n"+("技术替代风险待核实，技术信息不足。\n\n").repeat(160));
        var before=InvestigationQaTest.fingerprints(root);
        var riskQuestion=new InvestigationQa.Question("当前主要风险是什么？",List.of());
        var risk=qa.answer(riskQuestion,"running",null,Map.of());
        String answer=str(risk.get("answer"));
        check(answer.contains("市场价格下滑")&&answer.contains("偿债风险")&&answer.contains("客户集中风险"),"risk fallback directly lists cross-skill findings: "+answer);
        check(!answer.contains("| 预警指标 | 当前状态 |"),"table headers do not count as risk findings");
        check(!answer.contains("以下是当前调查中可核对的相关原文"),"not a generic link-only answer");
        var gapQuestion=new InvestigationQa.Question("还缺哪些调查材料？",List.of(map("role","user","content","当前主要风险是什么？")));
        var noHistory=new InvestigationQa.Question(gapQuestion.text(),List.of());
        var corpus=qa.collect("running",null);
        check(qa.select(corpus,gapQuestion).stream().map(InvestigationQa.Source::id).toList().equals(qa.select(corpus,noHistory).stream().map(InvestigationQa.Source::id).toList()),"previous risk question does not contaminate materials retrieval");
        var gap=qa.answer(gapQuestion,"running",null,Map.of());String gaps=str(gap.get("answer"));
        check(gaps.contains("银行流水及审计报告未提供")&&gaps.contains("征信报告、合同发票缺失")&&gaps.contains("行业统计资料未取得"),"missing materials visible in answer: "+gaps);
        check(!gaps.contains("| 未提供 | 未提供 |")&&!gaps.contains("| 2021 | 数据缺失 |"),"empty table placeholders are not meaningful answers");
        check(!gaps.contains("市场价格下滑")&&!gaps.contains("客户集中风险"),"gaps answer excludes unrelated risk sentences");
        check(gaps.contains("调查尚未完成")&&gaps.contains("原文摘录"),"partial scope and fallback distinguished");
        for(Object value:arr(gap.get("citations"))){var ref=obj(value);var source=qa.source(str(ref.get("source_id")),"running",null);check(source!=null&&source.text().contains(str(ref.get("quote"))),"fallback quote is verbatim");}
        check(InvestigationQa.parseAnswer("```json\n{\"response\":{\"answer\":\"材料缺失\",\"citations\":[{\"source_id\":\"S2\"}]}}\n```").get("answer").equals("材料缺失"),"fenced and wrapped response accepted");
        check(arr(InvestigationQa.parseAnswer("材料缺失[S2]，需核实【S3】。").get("citations")).size()==2,"explicit source markers parsed without inventing references");
        try{InvestigationQa.parseAnswer("这是无来源的结论");throw new AssertionError("unreferenced prose accepted");}catch(IllegalArgumentException expected){checks++;}
        check(arr(InvestigationQa.parseAnswer("银行流水缺失[4]，征信报告未取得[6]。").get("citations")).size()==2,"actual model plain numbered citations accepted");
        var unknown=qa.answer(new InvestigationQa.Question("明天天气如何？",List.of()),"running",null,Map.of());
        check(unknown.get("answer_mode").equals("insufficient")&&arr(unknown.get("citations")).isEmpty(),"unsupported questions do not return unrelated sources");
        var failure=qa.answer(new InvestigationQa.Question("调查失败的原因是什么？",List.of()),"running",null,Map.of());
        check(str(failure.get("answer")).contains("尚未标记失败"),"running task not invented as failed");
        var redlines=new ArrayList<Object>();for(int i=1;i<=7;i++)redlines.add(map("code","D"+i,"title","红线"+i,"status","pending","reason","核查资料缺失，待核实。"));
        write(root.resolve("redline-review.json"),json(map("items",redlines)));
        var redline=qa.answer(new InvestigationQa.Question("D1-D7哪些待核实？",List.of()),"succeeded",null,Map.of());
        for(int i=1;i<=7;i++)check(str(redline.get("answer")).contains("D"+i+" "),"all seven pending redlines visible: D"+i);
        Files.delete(root.resolve("redline-review.json"));
        check(before.equals(InvestigationQaTest.fingerprints(root)),"retrieval and fallback never mutate outputs");
        System.out.println("PASS "+checks+" Q&A subject relevance assertions");
    }
}
