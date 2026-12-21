package com.credit.agent;

import com.credit.support.AuditTrail;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static com.credit.support.Support.*;

public class StepProtocolTest {
    static void check(boolean condition,String reason) { if (!condition) throw new AssertionError(reason); }
    static void reject(Runnable run) {
        try {run.run();} catch (IllegalArgumentException expected) {return;}
        throw new AssertionError("accepted invalid result");
    }
    static final Request REQUEST=new Request("demo009","京东方E","2025","贷前尽调","tester","agentscope",map());
    static final Map<String,Object> VALID=map("status","insufficient_data","summary","需补充证明材料",
            "evidence_refs",List.of(),"missing_sources",List.of("合同"),"risk_signals",List.of());

    static void sdk() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var requests=Collections.synchronizedList(new ArrayList<Map<String,Object>>());
        server.createContext("/v1/chat/completions",exchange->{
            try {
                requests.add(obj(parse(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8))));
                var msg=map("role","assistant","content",json(VALID));
                byte[] data=json(map("choices",List.of(map("message",msg,"finish_reason","stop")))).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,data.length);
                exchange.getResponseBody().write(data);
            } finally {exchange.close();}
        });
        server.start();
        try {
            var settings=AgentScopeAgent.settings(Map.of("LLM_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort()+"/v1",
                    "LLM_MODEL","stub","LLM_API_KEY","stub","LLM_NATIVE_STEPS","true"));
            var box=new Toolbox(node("industry"),REQUEST);
            var trail=new AuditTrail(Files.createTempDirectory("step-native-"),REQUEST);
            for (String step:List.of("skill_step:0","")) {
                box.activeStep=step.isEmpty()?null:step;
                var base=new AgentScopeAgent(settings,box,trail,"按当前步骤分析");
                var reply=base.replyStep("只返回步骤JSON");
                check(SkillExecution.decode(reply.raw(),reply.structured()).value().equals(VALID),"SDK decode");
                var request=requests.get(requests.size()-1);
                check(Boolean.TRUE.equals(obj(obj(request.get("response_format")).get("json_schema")).get("strict")),"strict schema");
                check("json_schema".equals(obj(request.get("response_format")).get("type")),"native schema");
                if (!step.isEmpty()) check(!arr(request.get("tools")).isEmpty(),"with tools");
                else {
                    check(arr(request.get("tools")).isEmpty(),"without tools");
                    base.reportWriter(settings,box,trail,"报告").reply("报告正文");
                    check(!requests.get(requests.size()-1).containsKey("response_format"),"writer still markdown");
                }
            }
        } finally {server.stop(0);}
    }

    public static void main(String[] args) throws Exception {
        if (args.length<2) sdk();
        var box=new Toolbox(node("verification"),REQUEST);
        var trail=new AuditTrail(Files.createTempDirectory("wrapper-"),REQUEST);
        check(box.evidence.upstreamHint().isEmpty(),"no placeholder");
        SkillExecution.execute(prompt->{
            String key=List.of("response","result","step_result","data").get(box.skillStepEvents.size()%4);
            return new AgentScopeAgent.Response(json(map("step_id",box.activeStep,"validation_error","格式错误","verified_field",map(),key,VALID)),null);
        },box.node,"分析",trail.root,box,trail);
        check(box.failedSteps().isEmpty() && trail.events.stream().noneMatch(e->"retrying".equals(e.get("status"))),"wrapped results");
        reject(()->SkillExecution.decode("",map("result",VALID,"response",VALID)));
        reject(()->SkillExecution.decode("",map("data",VALID,"status","completed")));
        var inputs=map("industry",map("steps",List.of(map("step","skill_step:1","evidence_refs",List.of("private-path")),
                map("step","skill_step:2","summary_origin","system_limited"))));
        var index=box.evidence;
        index.registerUpstream(inputs);
        var view=json(Handoff.stepView(inputs,index));
        check(view.contains("U001") && !view.contains("private-path") && json(inputs).contains("private-path"),"compact view");
        var refs=map("evidence_refs",List.of("U001"));
        index.resolve(refs,new HashSet<>());
        check(arr(refs.get("evidence_refs")).equals(List.of("upstream/industry/skill_step:1")),"canonical ref");
        reject(()->index.resolve(map("evidence_refs",List.of("U002")),new HashSet<>()));
        var risk=new Toolbox(node("risk_evidence"),REQUEST);
        risk.activeStep="skill_step:6";
        risk.call("query_financial_data",map());
        String detail="财务报表——短期借款、长期借款、应付债券（有息负债到期结构）";
        var test=new LinkedHashMap<>(VALID);
        test.put("missing_sources",List.of(detail,"净利润","合同"));
        var changes=new LinkedHashSet<String>();
        StepValidator.verify(test,risk,changes,new ArrayList<>());
        check(arr(test.get("missing_sources")).equals(List.of(detail,"合同")) && !changes.isEmpty(),"isolate one gap");
        reject(()->StepValidator.verify(map("status","insufficient_data","summary","净利润缺失","missing_sources",List.of("净利润")),risk,changes,new ArrayList<>()));
        if (args.length>0) {
            var dir=Path.of(args[0]).resolve("diagnostics/verification");
            var raw=Files.readString(dir.resolve("skill_step_3_2.raw.md"));
            var replay=new Toolbox(node("verification"),REQUEST);
            var replayTrail=new AuditTrail(Files.createTempDirectory("historical-step-"),REQUEST);
            SkillExecution.execute(prompt->{
                if (!"skill_step:3".equals(replay.activeStep)) return new AgentScopeAgent.Response("",VALID);
                boolean retry=prompt.contains("上次结果未通过校验");
                if (retry) check(prompt.contains("结构示例") && !prompt.contains("previous_response"),"correction template");
                return new AgentScopeAgent.Response(retry?raw:Files.readString(dir.resolve("skill_step_3_1.raw.md")),null);
            },replay.node,"分析",replayTrail.root,replay,replayTrail);
            check(replay.failedSteps().isEmpty() && replayTrail.events.stream().filter(e->"retrying".equals(e.get("status"))).count()==1,"historical step recovers");
            var handoffs=map();
            for (String key:List.of("industry","equity","financial"))
                handoffs.put(key,parse(Files.readString(Path.of(args[0],"handoffs",key+".json"))));
            index.registerUpstream(handoffs);
            int before=json(handoffs).length(),after=json(Handoff.stepView(handoffs,index)).length();
            check(before>after,"historical context reduced");
            System.out.println("Main engine upstream JSON chars "+before+" -> "+after);
            var parsed=SkillExecution.decode(raw,null,"skill_step:3");
            check("insufficient_data".equals(parsed.value().get("status")),"historical response");
        }
        System.out.println("PASS step protocol, native SDK, evidence scope, gap isolation");
    }
}
