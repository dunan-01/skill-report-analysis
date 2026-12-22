package com.credit.agent;

import com.credit.support.AuditTrail;
import static com.credit.support.Support.*;
import java.nio.file.Files;
import java.util.*;

public class StepProjectionTest {
    static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }

    static List<String> exposed(Toolbox box) {
        return box.schema().stream().map(s -> str(obj(obj(s).get("function")).get("name"))).toList();
    }

    public static void main(String[] args) throws Exception {
        var request = new Request("DEMO001","模拟测试企业","2025","贷前尽调","tester","agentscope",map());
        var config = obj(parse(resource("skill-context.json")));
        int count=0;
        for (var node:NODES) {
            var rules = obj(obj(config.get("skills")).get(node.skill()));
            for (var step:Skills.checklist(node)) {
                check(rules.containsKey(step.label().split("：",2)[1]),"missing plan "+node.key()+step.label());
                count++;
            }
        }
        var industry=SkillContextPlan.batch("credit-industry-analysis",List.of("skill_step:0","skill_step:1"));
        var refs=industry.referenceText("credit-industry-analysis");
        check(refs.contains("数据源与质量要求") && refs.contains("行业分析标准框架")
                && !refs.contains("产业链分析方法"),"group reference union");
        var group=SkillContextPlan.batch("enterprise-risk-warning",List.of("skill_step:5","skill_step:6"));
        check(group.tools().containsAll(List.of("query_fund_flow","query_equity_graph","query_litigation"))
                && group.fieldsByTool().get("query_business_info").containsAll(List.of("all_sh_names","exception_count")),"group field union");

        var due=new Toolbox(node("due_diligence"),request);
        due.activeStep="skill_step:2";
        due.call("query_business_info",map());
        String first=json(due.preparedData.get("query_business_info"));
        due.call("query_equity_graph",map());
        check(first.equals(json(due.preparedData.get("query_business_info"))),"other tool cannot pollute first snapshot");
        String snapshot=json(due.preparedData);
        String basic=json(ModelContext.tools(due));
        check(basic.contains("employerName") && !basic.contains("all_sh_names") && !basic.contains("query_equity_graph"),
                "basic step omits ownership fields and evidence");
        check(exposed(due).equals(due.availableTools()),"on-demand permissions retained");
        var selected=due.call("query_business_info",map("field_codes",List.of("all_sh_names")));
        check(obj(selected.get("selected_fields")).containsKey("all_sh_names"),"drill down on omitted field");
        due.activeStep="skill_step:4";
        check(json(ModelContext.tools(due)).contains("all_sh_names") && json(due.preparedData).equals(snapshot),
                "ownership fields restored without mutation");

        var trail=new AuditTrail(Files.createTempDirectory("projection-"),request);
        var financial=new Toolbox(node("financial"),request);
        AgentScopeAgent.prepareData(financial,trail);
        financial.activeStep="skill_step:2";
        String full=json(financial.preparedData);
        var view=ModelContext.tools(financial);
        var raw=obj(view.get("query_financial_data"));
        check(!obj(raw.get("evidence_ids")).isEmpty() && exposed(financial).isEmpty(),"complete prefetch hides all tools");
        var table=obj(raw.get("raw_fields"));
        var columns=arr(table.get("columns"));
        var rows=arr(table.get("rows"));
        var original=arr(obj(financial.preparedData.get("query_financial_data")).get("raw_fields"));
        check(rows.size()==original.size() && rows.size()>0,"all financial rows retained");
        for(int i=0;i<rows.size();i++) {
            var row=obj(original.get(i));
            check(columns.stream().map(row::get).toList().equals(rows.get(i)),"lossless financial table");
        }
        check(full.equals(json(financial.preparedData)) && json(view).length()<full.length(),"smaller view, unchanged source");
        financial.activeStep="skill_step:0";
        ModelContext.tools(financial);
        check(exposed(financial).equals(List.of("calculate_financial_indicators")),"non-priority prefetch available");
        financial.stepPlan=new SkillContextPlan(List.of(),List.of(),3,false,4000,List.of(),Map.of());
        var clipped=ModelContext.tools(financial);
        check(json(clipped).length()<=4000 && exposed(financial).contains("query_financial_data"),"budget fallback exposes omitted tool");
        String indicators=json(financial.calculated);
        financial.call("query_financial_data",map());
        check(!indicators.equals("{}") && json(financial.calculated).equals(indicators),"drill down retains indicators");
        var related=new Toolbox(node("related_party"),request);
        AgentScopeAgent.prepareData(related,trail);
        related.activeStep="skill_step:1";
        var status=obj(ModelContext.tools(related).get("get_data_source_status"));
        check(!json(status).contains("field_exceptions") && json(status).contains("is_mock"),"source status does not invent missing fields");
        check(exposed(related).equals(List.of("get_transaction_flows")),"supplement only");
        related.activeStep="skill_step:3";
        ModelContext.tools(related);
        check(exposed(related).isEmpty(),"full related data supplied");
        System.out.println("PASS "+count+" step plans, group union, field isolation, evidence, prefetch and fallback tools");
    }
}
