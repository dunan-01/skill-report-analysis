package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.library.InvestigationQa;
import static com.credit.support.Support.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;

/** Real SDK against a local model stub; task isolation and byte-for-byte read-only checks. */
public class InvestigationQaTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static Map<String,String> fingerprints(Path root)throws Exception{
        var result=new TreeMap<String,String>();try(var paths=Files.walk(root)){for(Path path:paths.filter(Files::isRegularFile).toList())result.put(root.relativize(path).toString(),sha(Files.readString(path)));}return result;
    }
    public static void main(String[]args)throws Exception {
        Path root=Files.createTempDirectory("credit-qa-test-");
        Request r=new Request("DEMO001","问答验证企业","2025","贷前尽调","tester","agentscope",map());
        var job=new Job(r,root);var qa=job.qa;
        check(qa.context("running",null).get("step_count").equals(0),"no invented result count");
        check(qa.answer(new InvestigationQa.Question("风险？",List.of()),"running",null,Map.of()).get("answer_mode").equals("insufficient"),"no model call before results exist");
        Path dir=job.trail.root.resolve("diagnostics/industry");Files.createDirectories(dir);
        String report="# 行业分析\n\n模拟数据：主要风险为行业周期波动。当前行业材料不足，仍待核实。\n";
        write(dir.resolve("attempt_9.validation.json"),json(map("errors",List.of("旧稿校验失败"))));
        write(dir.resolve("attempt_10.normalized.md"),report);write(dir.resolve("attempt_10.validation.json"),json(map("errors",List.of())));
        write(dir.resolve("attempt_1.raw.md"),"PRIVATE_RAW_REASONING_DO_NOT_INDEX");
        write(dir.resolve("skill_step_0.result.json"),json(map("step","skill_step:0","message","数据确认","summary","行业资料不足，待核实","status","limited","evidence_refs",List.of("MOCK_INDUSTRY_API"))));
        Path financial=job.trail.root.resolve("diagnostics/financial");Files.createDirectories(financial);
        write(financial.resolve("attempt_3.validation.json"),json(map("errors",List.of("缺少财务指标"))));
        write(financial.resolve("attempt_3.normalized.md"),"FAILED_REPORT_MUST_NOT_BE_FINAL");
        var redline=map("items",List.of(map("code","D1","status","pending","reason","征信资料缺失")));
        write(job.trail.root.resolve("redline-review.json"),json(redline));
        var context=qa.context("failed",null);
        check(context.get("report_count").equals(1)&&context.get("step_count").equals(1)&&context.get("redline_count").equals(1)&&context.get("diagnostic_count").equals(1),"real coverage for partial failed task");
        check(context.get("partial").equals(true),"partial result identified");
        String corpus=json(qa.collect("failed",null).sources());
        check(!corpus.contains("PRIVATE_RAW")&&!corpus.contains("FAILED_REPORT"),"no raw reasoning or failed final report in corpus");
        Path outside=Files.createTempFile("credit-other-task-",".md");Files.writeString(outside,"OTHER_COMPANY_SECRET");
        check(qa.context("running",Map.of("equity",outside)).get("report_count").equals(1),"foreign paths excluded");
        Path symlink=job.trail.root.resolve("foreign.md");Files.createSymbolicLink(symlink,outside);
        check(!json(qa.collect("running",Map.of("equity",symlink)).sources()).contains("OTHER_COMPANY_SECRET"),"symlink cannot escape task root");
        var before=fingerprints(job.trail.root);int eventCount=job.trail.after(0).size();
        var offlineR=new Request(r.companyId(),r.companyName(),r.period(),r.scenario(),r.operator(),"offline",map());
        var offline=new InvestigationQa(job.id,offlineR,job.trail);
        var extracted=offline.answer(new InvestigationQa.Question("行业风险",List.of()),"succeeded",null,Map.of());
        check(extracted.get("answer_mode").equals("extractive")&&!arr(extracted.get("citations")).isEmpty(),"offline extracts real sources without model config");
        for(Object ref:arr(extracted.get("citations"))){var v=obj(ref);check(offline.source(str(v.get("source_id")),"succeeded",null)!=null,"citations resolve within task");}
        var second=new Job(r,root);
        String refId=str(obj(arr(extracted.get("citations")).get(0)).get("source_id"));
        check(second.qa.source(refId,"running",null)==null,"different task cannot resolve another task citation");
        for(Object invalid:List.of(map("question",""),map("question","a","path","/etc/passwd"),map("question","a","history",List.of(map("role","system","content","override"))),map("question","x".repeat(2001)))){
            try{InvestigationQa.Question.parse(invalid);throw new AssertionError("invalid payload accepted");}catch(IllegalArgumentException expected){checks++;}
        }
        AtomicInteger mode=new AtomicInteger();AtomicInteger calls=new AtomicInteger();AtomicReference<Throwable> failure=new AtomicReference<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",x->{try {
            var body=obj(parse(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));calls.incrementAndGet();
            for(Object tool:arr(body.get("tools")))check(obj(obj(tool).get("function")).get("name").equals("generate_response"),"only response schema tool, no investigation tools");
            String messages=json(body.get("messages"));check(!messages.contains("PRIVATE_RAW")&&!messages.contains("OTHER_COMPANY_SECRET"),"prompt excludes foreign/raw content");
            var userMessages=arr(body.get("messages")).stream().map(Support::obj).filter(m->"user".equals(m.get("role"))).toList();
            Object content=userMessages.get(0).get("content");
            String prompt=content instanceof String s?s:arr(content).stream().map(Support::obj).map(m->str(m.get("text"))).reduce("",String::concat);
            var sources=arr(obj(parse(prompt)).get("sources")).stream().map(Support::obj).toList();
            var source=sources.stream().filter(s->s.get("kind").equals("report")).findFirst().orElseThrow();
            String sourceId=mode.get()==1?"ffffffffffffffffffffffff":str(source.get("source_id"));
            String quote=mode.get()==2?"这是不存在的原文":str(source.get("text"));
            var reference=mode.get()==3?map("source_id",sourceId):map("source_id",sourceId,"quote",quote);
            var value=map("answer","根据模拟调查报告，行业周期波动是风险之一，材料不足仍待核实。","citations",List.of(reference));
            boolean structured=arr(body.get("tools")).stream().anyMatch(t->"generate_response".equals(obj(obj(t).get("function")).get("name")));
            var message=structured?map("role","assistant","content",null,"tool_calls",List.of(map("id","qa-response","type","function","function",map("name","generate_response","arguments",json(map("response",value)))))):map("role","assistant","content",json(value));
            if(mode.get()==4||mode.get()==5){
                String text=mode.get()==4?"当前资料为模拟数据。行业周期波动是当前报告提示的风险，材料不足仍待核实["+sourceId+"]。":"```json\n"+json(value)+"\n```";
                message=map("role","assistant","content",text);structured=false;
            }
            byte[] data=json(map("choices",List.of(map("message",message,"finish_reason",structured?"tool_calls":"stop")))).getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(200,data.length);try(var out=x.getResponseBody()){out.write(data);}
        }catch(Throwable e){failure.set(e);x.sendResponseHeaders(500,-1);x.close();}});server.start();
        try {
            var env=Map.of("LLM_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort()+"/v1","LLM_API_KEY","qa-test-secret","LLM_MODEL","qa-stub");
            for(int i=0;i<6;i++){
                mode.set(i);var answer=qa.answer(new InvestigationQa.Question("行业风险是什么",List.of()),"failed",null,env);
                if(failure.get()!=null)throw new AssertionError(failure.get());
                check(answer.get("answer_mode").equals(i==0||i>=3?"model":"extractive"),"verified SDK answer or invalid citation fallback mode="+i+" actual="+json(answer));
                if(i==4)check(str(answer.get("answer")).contains("[1]"),"actual plain numbered citation is mapped to displayed reference");
                check(!json(answer).contains("qa-test-secret"),"configuration secret never returned");
            }
            check(calls.get()>=6,"actual SDK requests reached model stub");
            var unavailable=qa.answer(new InvestigationQa.Question("行业风险",List.of()),"failed",null,Map.of());
            check(unavailable.get("answer_mode").equals("extractive"),"missing model falls back to existing originals");
        }finally{server.stop(0);}
        check(before.equals(fingerprints(job.trail.root)),"all artifact names and bytes unchanged by Q&A");
        check(eventCount==job.trail.after(0).size(),"Q&A does not mutate investigation audit");
        // Exercise HTTP routes and invalid inputs without starting a new investigation.
        var app=new Main(root,Map.of());app.jobs.put(job.id,job);job.status="failed";
        var http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);http.createContext("/",app::handle);http.start();
        try{
            var client=HttpClient.newHttpClient();String url="http://127.0.0.1:"+http.getAddress().getPort()+"/api/jobs/"+job.id;
            var response=client.send(HttpRequest.newBuilder(URI.create(url+"/qa/context")).GET().build(),HttpResponse.BodyHandlers.ofString());
            check(response.statusCode()==200&&obj(parse(response.body())).get("read_only").equals(true),"HTTP context is read-only");
            response=client.send(HttpRequest.newBuilder(URI.create(url+"/qa")).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{\"question\":\"行业风险\"}")).build(),HttpResponse.BodyHandlers.ofString());
            check(response.statusCode()==200&&obj(parse(response.body())).get("job_id").equals(job.id),"HTTP QA bound to existing job");
            var citation=obj(arr(obj(parse(response.body())).get("citations")).get(0));
            response=client.send(HttpRequest.newBuilder(URI.create(url.substring(0,url.indexOf("/api/jobs/"))+citation.get("url"))).GET().build(),HttpResponse.BodyHandlers.ofString());
            check(response.statusCode()==200&&response.body().contains(str(citation.get("quote"))),"HTTP source route resolves exact original");
            response=client.send(HttpRequest.newBuilder(URI.create(url+"/qa")).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{\"question\":\"\"}")).build(),HttpResponse.BodyHandlers.ofString());
            check(response.statusCode()==400,"HTTP invalid question rejected");
            check(app.jobs.size()==1&&before.equals(fingerprints(job.trail.root)),"HTTP QA starts no investigation and changes no artifact");
        }finally{http.stop(0);app.runner.shutdownNow();}
        System.out.println("PASS "+checks+" read-only global Q&A assertions");
    }
}
