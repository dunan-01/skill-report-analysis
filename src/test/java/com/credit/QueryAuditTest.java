package com.credit;

import com.credit.agent.AgentScopeAgent;
import com.credit.agent.Toolbox;
import com.credit.support.AuditTrail;
import java.nio.file.Files;
import java.util.*;
import static com.credit.support.Support.*;

public class QueryAuditTest {
    static final String FIN = "query_financial_data";
    static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
    static Map<String,Object> run(Toolbox box, AuditTrail trail, String name, Map<String,Object> args) throws Exception {
        return AgentScopeAgent.executeTool(box,trail,name,args,box.activeStep,"agent_tool");
    }
    static void reject(Toolbox box, AuditTrail trail, String name, Map<String,Object> args) throws Exception {
        try {
            run(box,trail,name,args);
            throw new AssertionError("invalid request accepted");
        } catch (IllegalArgumentException expected) {
            var event = trail.events.get(trail.events.size()-1);
            check("parameter_validation".equals(event.get("failure_category"))
                    && obj(event.get("invalid_parameter")).containsKey("shape"),"parameter category and safe metadata");
        }
    }
    public static void main(String[] args) throws Exception {
        var request = new Request("DEMO001","工具测试","2025","贷前尽调","tester","agentscope",map());
        var trail = new AuditTrail(Files.createTempDirectory("query-audit-"),request);
        var box = new Toolbox(node("due_diligence"),request);
        box.activeStep = "skill_step:1";
        for (var tool : box.availableTools()) {
            reject(box,trail,tool,map("field_codes",List.of("隐私字段987654321")));
            reject(box,trail,tool,map("field_codes",Collections.nCopies(31,"a")));
            reject(box,trail,tool,map("field_codes","SY02"));
            reject(box,trail,tool,map("私密键987654321",1));
        }
        reject(box,trail,"query_business_info",map("report_period","2025"));
        reject(box,trail,FIN,map("report_period","2022-2025"));
        reject(box,trail,FIN,map("report_period","2026年"));
        reject(box,trail,FIN,map("detail","false"));
        reject(box,trail,FIN,map("field_codes",List.of("2024/SY02","2025/SY07")));
        reject(box,trail,FIN,map("field_codes",List.of("2024/SY02","SY07")));
        check(box.payload==null && box.requiredToolFailures.isEmpty() && box.provider.endpointLoadCount("financial_info")==0,
                "invalid arguments never load or mark data unavailable");
        check(!Files.readString(trail.root.resolve("audit.jsonl")).contains("987654321"),"no raw parameter leak");
        var result = run(box,trail,FIN,map("field_codes",List.of("2024/营业收入","2024/SY02")));
        var years = obj(obj(obj(result.get("materials")).get("financial_records")).get("年度"));
        check(years.keySet().equals(Set.of("2024")) && obj(obj(years.get("2024")).get("科目")).keySet().equals(Set.of("SY02")),
                "single year and unique canonical subject");
        var snapshot = json(box.preparedData);
        reject(box,trail,FIN,map("report_period",2025,"field_codes",List.of("2024/SY02")));
        check(box.successfulTools.contains(FIN),"invalid follow-up keeps valid data");
        run(box,trail,FIN,map("report_period"," 2025年度 ","field_codes",List.of(" SY07 ")));
        var last = trail.events.get(trail.events.size()-1);
        check(Boolean.TRUE.equals(last.get("cache_hit")) && arr(last.get("normalized_fields")).size()==2
                && snapshot.equals(json(box.preparedData)),"cached projection preserves original");
        for (var tool : box.availableTools()) {
            if (tool.equals(FIN)) continue;
            var names = box.provider.fieldNames(tool);
            var entry = names.entrySet().stream().filter(e -> Collections.frequency(names.values(),e.getValue())==1
                    && str(e.getValue()).matches(".*[一-龥].*")).findFirst().orElseThrow();
            var selected = run(box,trail,tool,map("field_codes",List.of(entry.getValue())));
            check(obj(selected.get("selected_fields")).containsKey(entry.getKey()),"tool-scoped alias "+tool);
        }
        var config = obj(parse(resource("data-provider.internal.json")));
        var endpoints = obj(config.get("endpoints"));
        var labels = obj(obj(endpoints.get("element_business")).get("field_descriptions"));
        labels.put("alias_a","重复名称");
        labels.put("alias_b","重复名称");
        obj(endpoints.get("financial_info")).put("mock_response_pointer","/response");
        var path = trail.root.resolve("custom.json");
        write(path,json(config));
        var custom = new Toolbox(node("due_diligence"),request,
                com.credit.data.DataProvider.configured(Map.of("DATA_PROVIDER_CONFIG",path.toString())));
        custom.activeStep = "skill_step:1";
        reject(custom,trail,"query_business_info",map("field_codes",List.of("重复名称")));
        try {
            run(custom,trail,FIN,map());
            throw new AssertionError("bad mapping accepted");
        } catch (IllegalStateException expected) {
            check("processing".equals(trail.events.get(trail.events.size()-1).get("failure_category")),"mapping failure");
        }
        System.out.println("PASS on-demand validation, aliases, snapshot reuse and safe audit");
    }
}
