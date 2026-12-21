package com.credit;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.data.DataProvider;
import com.credit.agent.AgentScopeAgent;
import com.credit.agent.SkillExecution;
import com.credit.agent.Toolbox;
import static com.credit.support.Support.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;

/** Real SDK tool round trip: skill tools are available at every step; model chooses when to call. */
public class StepToolSdkTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[]args)throws Exception {
        var r=new Request("DEMO001","SDK分步验证企业","2025","贷前尽调","tester","agentscope",map());
        var provider=DataProvider.configured(Map.of());var box=new Toolbox(node("risk_evidence"),r,provider);
        var trail=new AuditTrail(Files.createTempDirectory("step-sdk-"),r);
        var rejectedOnce=new AtomicBoolean();
        var selected=new AtomicReference<String>();var failure=new AtomicReference<Throwable>();var queried=new AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{try {
            var body=obj(parse(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
            var toolNames=arr(body.get("tools")).stream().map(t->str(obj(obj(t).get("function")).get("name"))).toList();
            boolean allowed=true;
            check(toolNames.contains("query_financial_data")==allowed,"SDK exposes skill tools at every step");
            boolean hasToolResult=arr(body.get("messages")).stream().anyMatch(m->"tool".equals(obj(m).get("role")));
            Map<String,Object> message;String finish;
            if (selected.get().equals("skill_step:1") && rejectedOnce.compareAndSet(false,true)) {
                message=map("role","assistant","content",json(map("status","completed","summary","已取得模拟财报数据","evidence_refs",List.of("query_financial_data（模拟数据）"))));finish="stop";
            } else if (selected.get().equals("skill_step:1") && !hasToolResult) {
                check(json(body.get("messages")).contains("证据引用了尚未取得结果的工具：query_financial_data"),"SDK correction receives concrete evidence error");
                message=map("role","assistant","content",null,"tool_calls",List.of(map("id","invalid","type","function","function",map("name","query_financial_data","arguments",json(map("report_period","2024-2025"))))));
                finish="tool_calls";
            } else if (selected.get().equals("skill_step:1") && hasToolResult && queried.get()==0) {
                check(json(body.get("messages")).contains("parameter_validation"),"SDK receives safe validation feedback");
                message=map("role","assistant","content",null,"tool_calls",List.of(map("id","lookup","type","function","function",map("name","query_financial_data","arguments",json(map("field_codes",List.of("2025/营业收入")))))));
                finish="tool_calls";queried.incrementAndGet();
            } else {
                message=map("role","assistant","content",json(map("status","insufficient_data","summary","按已取得资料分析，其余材料不足","evidence_refs",List.of())));finish="stop";
            }
            byte[] data=json(map("choices",List.of(map("message",message,"finish_reason",finish)))).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,data.length);exchange.getResponseBody().write(data);
        } catch(Throwable error){failure.set(error);exchange.sendResponseHeaders(500,-1);}finally{exchange.close();}});
        server.start();
        try {
            var settings=new AgentScopeAgent.Settings("http://127.0.0.1:"+server.getAddress().getPort()+"/v1","stub","stub",false);
            var base=new AgentScopeAgent(settings,box,trail,"按当前步骤分析");
            SkillExecution.execute(prompt->{selected.set(box.activeStep);return base.stepAgent(settings,box,trail,"按当前步骤分析").replyStep(prompt);},node("risk_evidence"),"调查",trail.root,box,trail);
            if(failure.get()!=null)throw new AssertionError(failure.get());
            check(queried.get()==1 && provider.endpointLoadCount("financial_info")==1,"SDK executes one requested business lookup");
            check(trail.after(0).stream().anyMatch(e->"tool:query_financial_data".equals(e.get("step"))&&"succeeded".equals(e.get("status"))&&"skill_step:1".equals(e.get("parent_step"))),"SDK audit records actual step ownership");
            check(trail.events.stream().anyMatch(e -> "parameter_validation".equals(e.get("failure_category")))
                    && trail.events.stream().anyMatch(e -> arr(e.get("normalized_fields")).contains("field_codes")),"SDK validation and normalization audited");
            check(box.schema().isEmpty(),"final writer has no on-demand query tools");
            System.out.println("PASS SDK skill-level registration, actual query round trip and audit ownership");
        } finally {server.stop(0);}
    }
}
