package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.data.DataProvider;
import com.credit.data.BusinessDataClient;
import com.credit.agent.ModelContext;
import com.credit.job.JobStore;
import static com.credit.support.Support.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** 截图契约、接口级Mock与真实HTTP替身共享适配链路，不访问业务网关。 */
public final class SharedInterfacesTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static Map<String,Object> config(){return obj(parse(resource("data-provider.internal.json")));}
    static Request request(){return Request.validate(map("company_id","TEST001","company_name","接口回归模拟企业","report_period","2025","scenario","贷前尽调","operator","tester","mode","agentscope","interface_params",map("entIdNo","TEST-CERT","appId","TEST-APP","applyNo","TEST-APPLY","sceneId","02","projectId","TEST-PROJECT","entIdType","02","applyType","02","indIdNo","TEST-PERSON","loanCustIdNo","TEST-LOAN","picMapTaskId","TEST-TASK","indName","模拟联系人","purchaser12MonInvoiceAmountTaxSum",0,"last12MonSalesInvoiceAmountTaxSum",0)));}
    static void fails(Runnable r){try{r.run();throw new AssertionError("expected failure");}catch(IllegalArgumentException|IllegalStateException expected){checks++;}}
    public static void main(String[] args)throws Exception {
        var c=config();var r=request();var p=DataProvider.configured(Map.of());
        check(obj(c.get("endpoints")).size()==7,"seven interfaces");check(!p.real(),"default mock");
        var results=new LinkedHashMap<String,Map<String,Object>>();
        for(var n:NODES)results.put(n.key(),p.load(n.key(),r));
        fails(()->p.load("ghost",r));
        var copy=p.load("financial",r);
        copy.clear();
        check(p.load("financial",r).equals(results.get("financial")),"group cache returns isolated copies");
        for(String name:obj(c.get("endpoints")).keySet())check(p.endpointLoadCount(name)==1,"shared endpoint cache: "+name);
        var records=arr(results.get("financial").get("records"));check(records.size()==136,"136 original financial amounts retained");
        for(String name:List.of("industry","risk_evidence","due_diligence"))check(obj(results.get(name).get("materials")).get("financial_records").equals(records),"shared finance "+name);
        for(var n:NODES) {
            var data=results.get(n.key());var calls=arr(obj(obj(c.get("providers")).get(n.key())).get("calls"));
            check(obj(data.get("source_metadata")).size()==calls.size(),"configured sources only "+n.key());
            var original = json(data);
            var view = ModelContext.result(data);
            check(!json(view).contains("\"raw_response\"") && original.equals(json(data)), "keep original snapshot outside prompt "+n.key());
            check(Objects.equals(data.get("materials"),view.get("materials"))
                    && Objects.equals(data.get("data_source_availability"),view.get("data_source_availability")), "keep normalized evidence "+n.key());
            System.out.println("Mock "+n.key()+" payload chars: "+original.length()+" -> "+json(view).length());
            for(Object call:calls)check("available".equals(obj(obj(data.get("source_metadata")).get(obj(call).get("endpoint"))).get("status")),"actual query successful "+n.key());
        }
        var main=obj(results.get("due_diligence").get("materials"));check(main.containsKey("invoice_metrics"),"main engine invoice");
        check(arr(main.get("invoice_unresolved_fields")).size()==2,"negative sentinel not normalized to zero");
        check(obj(main.get("invoice_metrics")).get("last12MonSalesInvoHas3MonTranCounterNum")==null,"unknown count remains null");
        var related=results.get("related_party");check(Boolean.FALSE.equals(related.get("transactions_provided")),"funding summary isn't full flow");
        check(arr(related.get("transactions")).isEmpty(),"no fabricated flow rows");
        check(arr(obj(related.get("equity_graph")).get("edges")).isEmpty(),"no fabricated shareholding");
        check(arr(related.get("internal_related_legal")).isEmpty(),"numeric list indicator isn't a list");
        check(!obj(results.get("verification").get("materials")).containsKey("structured_transactions"),"verification no extra endpoints");
        fails(()->BusinessDataClient.requestBody(obj(obj(c.get("endpoints")).get("financial_info")),new Request("ID","企业","2025","调查","操作人","agentscope",map())));
        var req=obj(BusinessDataClient.requestBody(obj(obj(c.get("endpoints")).get("financial_info")),r).get("request"));
        check(req.get("entIdNo").equals("TEST-CERT")&&!req.containsKey("company_id"),"actual certificate field; no internal id fallback");
        check(!req.containsKey("fnrptCodt")&&req.get("fnrptTpcd").equals("4"),"optional omitted and annual default");
        fails(()->DataProvider.configured(Map.of("DATA_PROVIDER_MODE","real","DATA_PROVIDER_CONFIG","config/data-provider.internal.json")));
        fails(()->Request.validate(map("interface_params",map("url","http://bad"))));
        var temp=Files.createTempDirectory("interface-contract-test-");
        var received=new ConcurrentHashMap<String,Map<String,Object>>();var status=new java.util.concurrent.atomic.AtomicReference<>("000000");
        var failure=new java.util.concurrent.atomic.AtomicBoolean(false);
        var unwrapped=new java.util.concurrent.atomic.AtomicBoolean(false);var mismatch=new java.util.concurrent.atomic.AtomicBoolean(false);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{try {
            String key=exchange.getRequestURI().getPath().substring(1);
            var body=obj(parse(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));received.put(key,obj(body.get("request")));
            var raw=obj(obj(parse(resource("mock/interfaces/"+key+".json"))).get("response"));
            if(key.equals("element_business"))raw.put("credit_code",obj(body.get("request")).get("entIdNo"));
            if(key.equals("financial_info"))raw.put("returnCode",status.get());
            if(failure.get())raw.put("status","error");
            if(mismatch.get())raw.put("company",map("company_id","OTHER"));
            if (!key.equals("financial_info")) raw = map("returnCode","000000","data",raw);
            byte[] bytes=json(unwrapped.get()?raw:map("response",raw)).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);
        }finally{exchange.close();}});server.start();
        try {
            var live=config();obj(live.get("endpoints")).forEach((k,v)->{var e=obj(v);e.put("contract_confirmed",true);e.put("url","http://127.0.0.1:"+server.getAddress().getPort()+"/"+k);if(k.equals("financial_info"))e.put("financial_currency","CNY");});
            Path f=temp.resolve("live.json");write(f,json(live));var env=Map.of("DATA_PROVIDER_MODE","real","DATA_PROVIDER_CONFIG",f.toString());
            var http=DataProvider.configured(env);for(var n:NODES)http.load(n.key(),r);
            check(received.size()==7,"HTTP requests reach seven shared interfaces");
            check(received.get("invoice_original").get("rel_ent_names_lv1").equals(List.of("模拟关联企业甲","模拟关联企业乙","模拟关联企业丙")),"graph names passed to invoice");
            check(received.get("pboc_fund_flow").get("purchaser12MonInvoiceAmountTaxSum").equals(0),"zero is preserved");
            check(!received.get("fahai_litigation").containsKey("entIdType"),"endpoint-specific params");
            check(Boolean.TRUE.equals(obj(obj(http.load("financial",r).get("source_metadata")).get("financial_info")).get("is_mock")),"supplier mock marker retained over HTTP");
            check(json(http.load("financial",r).get("records")).equals(json(records)),"same normalization mock and HTTP");
            unwrapped.set(true);check(arr(DataProvider.configured(env).load("financial",r).get("records")).size()==136,"flat screenshot response supported");
            status.set("000001");fails(()->DataProvider.configured(env).load("financial",r));
            var partial=DataProvider.configured(env).load("industry",r);check("unavailable".equals(obj(obj(partial.get("source_metadata")).get("financial_info")).get("status")),"optional finance pending degrades without records");
            check(!obj(partial.get("materials")).containsKey("financial_records"),"pending isn't zero valued data");status.set("000000");
            failure.set(true);check(obj(DataProvider.configured(env).load("verification",r).get("materials")).isEmpty(),"raw supplier failure remains a failure through adapter");failure.set(false);
            mismatch.set(true);fails(()->DataProvider.configured(env).load("verification",r));
        }finally{server.stop(0);}
        // Explicit caller invoice names take priority over derived graph names.
        var endpoint=obj(obj(c.get("endpoints")).get("invoice_original"));var params=new LinkedHashMap<>(r.interfaceParams());params.put("rel_ent_names_lv1",List.of("调用方指定企业"));
        check(obj(BusinessDataClient.requestBody(endpoint,new Request(r.companyId(),r.companyName(),r.period(),r.scenario(),r.operator(),r.mode(),r.materials(),params)).get("request")).get("rel_ent_names_lv1").equals(List.of("调用方指定企业")),"explicit invoice names preserved");
        check(!r.context().containsKey("interface_params") && !json(r.context()).contains("TEST-PERSON"),"sensitive interface params absent from public context");
        Path storeRoot=Files.createTempDirectory("interface-job-store-");
        var job=new Job("a".repeat(32),r,storeRoot,now(),"INTERFACE-STORE");job.status="failed";
        var store=new JobStore(storeRoot);store.save(job);
        var restored=store.load();check(restored.size()==1 && restored.get(0).r.interfaceParams().equals(r.interfaceParams()),"interface params survive task save/restore");
        var changed=new LinkedHashMap<>(r.interfaceParams());changed.put("entIdNo","OTHER-CERT");
        check(!r.equals(new Request(r.companyId(),r.companyName(),r.period(),r.scenario(),r.operator(),r.mode(),r.materials(),changed)),"idempotency identity includes interface params");
        var snapshot=DataProvider.configured(Map.of()).load("financial",r);
        var sourceReports=arr(obj(obj(obj(parse(resource("mock/interfaces/financial_info.json"))).get("response")).get("data")).get("rpList"));
        var expectedAudit=new HashMap<String,Integer>();var expectedAmount=new HashMap<String,java.math.BigDecimal>();
        for(Object report:sourceReports) {
            var rp=obj(report);for(Object field:arr(rp.get("fdList"))) {
                var ff=obj(field);String k=str(rp.get("fnrptCodt")).substring(0,4)+":"+str(ff.get("idx_cd"));
                expectedAudit.put(k,Integer.parseInt(str(rp.get("wthrAfrAudt"))));expectedAmount.put(k,new java.math.BigDecimal(str(ff.get("idx_nvaL"))));
            }
        }
        for(Object row:arr(snapshot.get("records"))) {
            var rr=obj(row);String k=str(rr.get("report_period"))+":"+str(rr.get("field_code"));
            check(rr.get("is_audited").equals(expectedAudit.get(k)),"per-report audit flag retained");
            check(new java.math.BigDecimal(str(rr.get("amount"))).compareTo(expectedAmount.get(k))==0,"financial amount retained by code and year");
        }
        System.out.println("PASS "+checks+" screenshot contract/interface mock and HTTP assertions");
    }
}
