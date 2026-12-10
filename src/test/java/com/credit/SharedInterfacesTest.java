package com.credit;

import static com.credit.Support.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** 六个共享接口的真实请求链路/Mock链路、八技能绑定、占位隔离和缺口处理。 */
public final class SharedInterfacesTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static Request request(String id){return new Request(id,"共享接口验证企业","2025","贷前尽调","tester","agentscope",map());}
    static Map<String,Object> config(){return obj(parse(resource("data-provider.internal.json")));}
    static void fails(Runnable operation,String text){try{operation.run();throw new AssertionError("expected: "+text);}catch(IllegalArgumentException|IllegalStateException expected){check(expected.getMessage().contains(text),expected.getMessage());}}
    public static void main(String[] args)throws Exception {
        var bindings = new LinkedHashMap<String,List<String>>();
        bindings.put("industry",List.of("financial_info"));bindings.put("risk_evidence",List.of("financial_info"));
        bindings.put("verification",List.of("element_business","fahai_litigation"));
        bindings.put("due_diligence",List.of("financial_info","element_business","element_graph","pboc_fund_flow","internal_related_legal","fahai_litigation"));
        bindings.put("equity",List.of("element_graph","element_business"));bindings.put("financial",List.of("financial_info"));
        bindings.put("related_party",List.of("element_graph","element_business","pboc_fund_flow","internal_related_legal"));
        bindings.put("risk_extraction",List.of("element_business"));
        var c=config();
        check(obj(c.get("endpoints")).size()==6,"exact six shared interfaces");
        for(var entry:bindings.entrySet())check(arr(obj(obj(c.get("providers")).get(entry.getKey())).get("calls")).stream().map(v->str(obj(v).get("endpoint"))).toList().equals(entry.getValue()),"user-specified binding: "+entry.getKey());
        check(!Files.exists(Path.of("src/main/resources/mock/financial.json")),"legacy per-skill Mock removed");
        var p=DataProvider.configured(Map.of());var r=request("REAL001");
        check(!p.real(),"default remains mock even with real URL placeholders");
        var pool=Executors.newFixedThreadPool(8);var results=new LinkedHashMap<String,Map<String,Object>>();
        try {
            var jobs=new LinkedHashMap<String,Future<Map<String,Object>>>();
            for(var n:NODES)jobs.put(n.key(),pool.submit(()->p.load(n.key(),r)));
            for(var e:jobs.entrySet())results.put(e.getKey(),e.getValue().get());
        } finally {pool.shutdownNow();}
        for(String endpoint:obj(c.get("endpoints")).keySet())check(p.endpointLoadCount(endpoint)==1,"one shared endpoint response per task: "+endpoint);
        for(var e:bindings.entrySet()){
            var data=results.get(e.getKey());
            check(obj(data.get("source_metadata")).keySet().equals(new LinkedHashSet<>(e.getValue())),"only configured queried sources listed: "+e.getKey());
            check(obj(data.get("company")).get("company_id").equals("REAL001"),"all packets bound to correct company");
            check(data.get("data_provider_mode").equals("mock"),"truthful mock provenance");
        }
        var finance=results.get("financial");var records=arr(finance.get("records"));
        check(records.size()==136,"financial source retains original 136 rows");
        for(String key:List.of("industry","risk_evidence","due_diligence"))check(obj(results.get(key).get("materials")).get("financial_records").equals(records),"shared financial rows unchanged: "+key);
        check(obj(obj(results.get("verification").get("materials")).get("business_registration")).get("movable_collateral_count").equals(2),"English key with Chinese business meaning supplied");
        check(!obj(results.get("verification").get("materials")).containsKey("structured_transactions"),"verification does not secretly load unconfigured funding interface");
        check(obj(results.get("due_diligence").get("materials")).containsKey("litigation_records"),"main engine receives all six interface materials");
        check(obj(obj(results.get("industry").get("source_metadata")).get("financial_info")).get("field_descriptions") instanceof Map,"field explanations reach model packet");
        check(!obj(results.get("industry").get("data_source_availability")).containsKey("credit_report_api"),"no blanket unavailable-source flags");
        obj(p.load("financial",r).get("company")).put("company_id","MUTATED");
        check(obj(p.load("financial",r).get("company")).get("company_id").equals("REAL001"),"shared cache cannot be mutated by callers");
        var fresh=DataProvider.configured(Map.of());fresh.load("industry",r);check(fresh.endpointLoadCount("financial_info")==1,"new task creates fresh shared snapshot");
        var financialEndpoint=obj(obj(c.get("endpoints")).get("financial_info"));
        check(obj(BusinessDataClient.requestBody(financialEndpoint,r).get("request")).get("company_id").equals("REAL001"),"request wrapper generated before transport");
        fails(()->DataProvider.configured(Map.of("DATA_PROVIDER_MODE","real","DATA_PROVIDER_CONFIG","config/data-provider.internal.json")),"占位");
        var temp=Files.createTempDirectory("shared-interface-test-");var draft=config();
        obj(obj(draft.get("endpoints")).get("element_business")).put("mock_resource","mock/interfaces/missing.json");
        Path optional=temp.resolve("optional.json");write(optional,json(draft));
        var partial=DataProvider.configured(Map.of("DATA_PROVIDER_MODE","mock","DATA_PROVIDER_CONFIG",optional.toString())).load("verification",r);
        check(obj(partial.get("materials")).containsKey("litigation_records")&&!obj(partial.get("materials")).containsKey("customer_info"),"optional failed source contributes no partial fields while other source continues");
        check(obj(obj(partial.get("source_metadata")).get("element_business")).get("status").equals("unavailable"),"only actual failed lookup records its state");
        var parsed=SkillExecution.parse("",map("status","not_executed","summary","本步未执行：当前材料不含原始影像"));
        check(parsed.value().get("status").equals("not_executed"),"step-level missing evidence can explicitly remain unexecuted");
        // 真实HTTP替身与Mock使用相同request/response、成功码、字段映射和共享响应逻辑。
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var counts=new ConcurrentHashMap<String,AtomicInteger>();
        var badIdentity=new AtomicBoolean();var badStatus=new AtomicBoolean();var malformed=new AtomicBoolean();
        server.createContext("/",exchange->{
            try {
                String key=exchange.getRequestURI().getPath().substring(1);
                counts.computeIfAbsent(key,k->new AtomicInteger()).incrementAndGet();
                var body=obj(parse(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
                if(!(body.get("request") instanceof Map))throw new AssertionError("request envelope missing");
                var payload=obj(DataProvider.bind(parse(resource("mock/interfaces/"+key+".json")),r));
                if(badIdentity.get())obj(obj(obj(payload.get("response")).get("data")).get("company")).put("company_id","OTHER-COMPANY");
                if(badStatus.get())obj(payload.get("response")).put("code","FAIL");
                if(malformed.get())obj(obj(payload.get("response")).get("data")).remove("customer_info");
                byte[] bytes=json(map("response",payload.get("response"))).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);
            }catch(Exception e){throw new RuntimeException(e);}finally{exchange.close();}
        });server.start();
        try {
            var live=config();String base="http://127.0.0.1:"+server.getAddress().getPort();
            obj(live.get("endpoints")).forEach((key,value)->{var e=obj(value);e.put("url",base+"/"+key);e.put("contract_confirmed",true);});
            obj(live.get("providers")).values().forEach(v->arr(obj(v).get("calls")).forEach(call->obj(call).put("mapping_status","confirmed")));
            Path path=temp.resolve("live.json");write(path,json(live));var env=Map.of("DATA_PROVIDER_MODE","real","DATA_PROVIDER_CONFIG",path.toString());
            var http=DataProvider.configured(env);
            for(var n:NODES)check(http.load(n.key(),r).get("data_provider_mode").equals("real"),"wrapped real HTTP response accepted: "+n.key());
            for(String endpoint:obj(live.get("endpoints")).keySet())check(counts.get(endpoint).get()==1,"real shared HTTP request only once: "+endpoint);
            check(Boolean.TRUE.equals(obj(obj(http.load("industry",r).get("source_metadata")).get("financial_info")).get("is_mock")),"HTTP transport never erases supplier mock marker");
            badIdentity.set(true);fails(()->DataProvider.configured(env).load("verification",r),"其他企业");badIdentity.set(false);
            badStatus.set(true);var degraded=DataProvider.configured(env).load("verification",r);
            check(obj(degraded.get("materials")).isEmpty(),"optional business failure cannot masquerade as returned material");
            fails(()->DataProvider.configured(env).load("financial",r),"接口失败");badStatus.set(false);
            malformed.set(true);var incomplete=DataProvider.configured(env).load("verification",r);
            check(!obj(incomplete.get("materials")).containsKey("business_registration"),"failed field mapping is atomic, not half-applied");
            malformed.set(false);
        }finally{server.stop(0);}
        System.out.println("PASS "+checks+" shared-interface mock/real pipeline assertions");
    }
}
