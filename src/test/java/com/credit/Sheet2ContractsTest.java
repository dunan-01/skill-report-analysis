package com.credit;
import com.credit.support.Support;
import com.credit.data.DataProvider;
import com.credit.data.BusinessDataClient;
import com.credit.data.InterfaceAdapters;
import com.credit.data.InterfaceContracts;
import com.credit.agent.AgentScopeAgent;
import static com.credit.support.Support.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Full Sheet2 schema, typed fixtures, legitimate negatives and cross-interface inputs. */
public final class Sheet2ContractsTest {
    static int checks;
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static void fails(Runnable r){try{r.run();throw new AssertionError("expected rejection");}catch(IllegalArgumentException|IllegalStateException expected){checks++;}}
    static Map<String,Object> config(){return obj(parse(resource("data-provider.internal.json")));}
    static Request request(Map<String,Object> params){return Request.validate(map("company_id","SHEET2-TEST","company_name","接口契约模拟企业","report_period","2025","scenario","贷前尽调","operator","tester","mode","agentscope","interface_params",params));}
    static Map<String,Object> adapt(String name,Map<String,Object> raw,Request r,Map<String,Object> c) {return InterfaceAdapters.adapt(name,raw,r,true,obj(obj(c.get("endpoints")).get(name)));}
    public static void main(String[] args)throws Exception {
        var c=config();var r=request(map("entIdNo","TEST-CERT","appId","APP","projectId","PROJECT","sceneId","02","applyNo","APPLY"));
        var counts=map("invoice_original",List.of(5,79),"fahai_litigation",List.of(7,36),"pboc_fund_flow",List.of(10,100),"internal_related_legal",List.of(6,2),"element_business",List.of(8,136),"element_graph",List.of(14,29));
        for(var e:counts.entrySet()) {
            String name=e.getKey();var ep=obj(obj(c.get("endpoints")).get(name));var expected=arr(e.getValue());
            check(obj(ep.get("request_field_specs")).size()==((Number)expected.get(0)).intValue(),"all request fields "+name);
            check(obj(ep.get("response_field_specs")).size()==((Number)expected.get(1)).intValue(),"all distinct response fields "+name);
            check(obj(ep.get("field_descriptions")).keySet().equals(obj(ep.get("response_field_specs")).keySet()),"English/Chinese mapping complete "+name);
            var fixture=obj(parse(resource(str(ep.get("mock_resource")))));var raw=obj(fixture.get("response"));
            check(raw.keySet().containsAll(obj(ep.get("response_field_specs")).keySet()),"full-field typed Mock "+name);
            InterfaceContracts.validate(raw,obj(ep.get("response_field_specs")),true);
            for(String field:obj(ep.get("response_field_specs")).keySet())check(!str(obj(obj(ep.get("response_field_specs")).get(field)).get("source_cells")).isBlank(),"field traceable to source row");
            var normalized=adapt(name,raw,r,c);check(normalized.get("raw_response").equals(raw),"normalization preserves raw payload "+name);
        }
        var invoice=obj(obj(parse(resource("mock/interfaces/invoice_original.json"))).get("response"));
        var normalized=adapt("invoice_original",invoice,r,c);var metrics=obj(normalized.get("invoice_metrics"));
        check(metrics.get("last12MonSalesInvoHas3MonTranCounterNum")==null && arr(normalized.get("unresolved_fields")).size()==2,"documented -1 sentinels only");
        check(metrics.get("last3MonTranMaxSupplierOfPurchaseAmountYoyRate").equals(-0.12),"legitimate negative growth retained");
        invoice.put("last12MonthProfit",-500000.0);check(obj(adapt("invoice_original",invoice,r,c).get("invoice_metrics")).get("last12MonthProfit").equals(-500000.0),"negative profit retained");
        invoice.remove("last12MonDiffCustomerNum");check(!obj(adapt("invoice_original",invoice,r,c).get("invoice_metrics")).containsKey("last12MonDiffCustomerNum"),"absent response field never default-filled");
        var business=obj(obj(parse(resource("mock/interfaces/element_business.json"))).get("response"));
        var businessSpecs=obj(obj(obj(c.get("endpoints")).get("element_business")).get("response_field_specs"));
        check(obj(businessSpecs.get("sh_30per_names")).get("type").equals("List"),"confirmed shareholder names are a list");
        var listNames=new LinkedHashMap<>(business);listNames.put("sh_30per_names",List.of("股东公司"));
        adapt("element_business",listNames,r,c);
        var invalidNames=new LinkedHashMap<>(business);invalidNames.put("sh_30per_names","股东公司");
        fails(()->adapt("element_business",invalidNames,r,c));
        var fundSpecs=obj(obj(obj(c.get("endpoints")).get("pboc_fund_flow")).get("response_field_specs"));
        check(str(obj(fundSpecs.get("last_1mths_proxy_out_amt")).get("description")).contains("近12个月"),"legacy 1mths key keeps confirmed twelve-month meaning");
        check(str(obj(fundSpecs.get("last_3mths_type_hb_rate")).get("description")).contains("同比"),"hb key keeps confirmed year-on-year meaning");
        var b=adapt("element_business",business,r,c);check(obj(b.get("customer_info")).get("industry_name").equals("通用设备制造业（模拟）"),"industry meaning maps to customer context");
        check(obj(b.get("business_registration")).get("exec_money_sum")==null,"default -1 execution amount not actual amount");
        check(obj(b.get("business_registration")).get("movable_collateral_count").equals(2),"mortgage count semantic mapping");
        business.put("staff_count",-9999);check(obj(adapt("element_business",business,r,c).get("business_registration")).get("staff_count")==null,"default missing headcount retained in raw only");
        business.remove("industry");
        check(!obj(adapt("element_business",business,r,c).get("customer_info")).containsKey("industry_name"),"missing industry stays absent");
        for (var empty : List.of(map(),map("other","only"),map("industry"," "),map("industry",null),
                map("staff_count",-9999),map("sh_30per_names",List.of()),map("data",map("industry","nested"))))
            fails(() -> adapt("element_business",empty,r,c));
        check(obj(adapt("element_business",map("staff_count",0),r,c).get("business_registration")).get("staff_count").equals(0),"zero is data");
        fails(() -> adapt("financial_info",map("rpList",List.of()),r,c));
        var graph=obj(obj(parse(resource("mock/interfaces/element_graph.json"))).get("response"));
        graph.put("investLt20List",json(graph.get("investLt20List")));
        var g=adapt("element_graph",graph,r,c);check(obj(arr(obj(g.get("equity_graph")).get("weighted_investments")).get(0)).get("weight").equals(0.3),"JSON-string weighted list decoded without inventing direct edge");
        check(arr(obj(g.get("equity_graph")).get("edges")).isEmpty(),"penetration weights aren't direct edges");
        graph.put("relationship_count",-1);check(obj(adapt("element_graph",graph,r,c).get("graph_metrics")).get("relationship_count")==null,"successful-no-result sentinel not zero relations");
        check(arr(obj(obj(c.get("endpoints")).get("element_graph")).get("contract_issues")).size()==1,"duplicated relateLt20List documented");
        var legal=obj(obj(parse(resource("mock/interfaces/internal_related_legal.json"))).get("response"));legal.put("hxb_relation_list_natPersonRel",1);
        var l=adapt("internal_related_legal",legal,r,c);check(obj(l.get("related_legal_flags")).get("natural_person_in_internal_related_list").equals(1),"1=yes natural-person flag exposed without fabricated people");
        var malformed=new LinkedHashMap<>(legal);malformed.put("hxb_relation_list_natPersonRel",List.of());fails(()->adapt("internal_related_legal",malformed,r,c));
        fails(()->request(map("nMths",2.5)));fails(()->request(map("amount1","4000000")));fails(()->request(map("appId",123)));
        var params=new LinkedHashMap<>(r.interfaceParams());params.putAll(map("dtAppr","2025-01-01","nMths",6,"amount1",100.0,"anyRelList",List.of("模拟企业"),"anyRelNoList",List.of("SIM-ID"),"syncIndexNo","SYNC","nsrsbh","ORG","regNo","REG"));
        var extended=request(params);var graphRequest=obj(BusinessDataClient.requestBody(obj(obj(c.get("endpoints")).get("element_graph")),extended).get("request"));
        check(graphRequest.get("anyRelList").equals(List.of("模拟企业")) && graphRequest.get("syncIndexNo").equals("SYNC"),"new list and graph identifiers transmitted");
        var fahaiRequest=obj(BusinessDataClient.requestBody(obj(obj(c.get("endpoints")).get("fahai_litigation")),extended).get("request"));check(fahaiRequest.get("dtAppr").equals("2025-01-01"),"approval date transmitted");
        var fundRequest=obj(BusinessDataClient.requestBody(obj(obj(c.get("endpoints")).get("pboc_fund_flow")),extended).get("request"));check(fundRequest.get("nMths").equals(6),"caller overrides default nMths=5");
        // 固定值不得覆盖 Mock 的证件、报表类型、资金流月份。
        var isolated = config();
        var mockBusiness = obj(obj(isolated.get("endpoints")).get("element_business"));
        mockBusiness.put("request_constants",map("entIdNo","REAL-ONLY","appId",123));
        var mock = new BusinessDataClient(Map.of(),isolated);
        var mockResult = mock.fetchTool("verification","query_business_info",request(map()));
        check(json(mockResult).contains("MOCK-ENT-CERT") && !json(mockResult).contains("REAL-ONLY"),"mock ignores real constants");
        fails(() -> request(map("common",map("entIdNo","TEST"))));
        // Real HTTP substitute checks data dependencies, not only isolated request construction.
        var received=new ConcurrentHashMap<String,Map<String,Object>>();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var custom = new java.util.concurrent.atomic.AtomicReference<Object>();
        server.createContext("/",exchange->{try {
            String name=exchange.getRequestURI().getPath().substring(1);var body=obj(parse(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));var req=obj(body.get("request"));received.put(name,req);
            var raw=obj(obj(parse(resource("mock/interfaces/"+name+".json"))).get("response"));
            if(name.equals("element_business")){raw.put("credit_code","DIFFERENT-TEST-CODE");raw.put("employerName",req.get("entName"));}
            Object wrapped = name.equals("financial_info") ? raw : json(map("returnCode","000000","data",raw));
            if (custom.get()!=null) wrapped=custom.get();
            byte[] bytes=json(map("response",wrapped,"isEncrypt",false)).getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);
        }finally{exchange.close();}});server.start();
        try {
            var live=config();obj(live.get("endpoints")).forEach((k,v)->{var ep=obj(v);ep.put("contract_confirmed",true);ep.put("url","http://127.0.0.1:"+server.getAddress().getPort()+"/"+k);if(k.equals("financial_info"))ep.put("financial_currency","CNY");});
            Path dir=Files.createTempDirectory("sheet2-http-");Path f=dir.resolve("live.json");write(f,json(live));var env=Map.of("DATA_PROVIDER_MODE","real","DATA_PROVIDER_CONFIG",f.toString());
            var mockProvider=DataProvider.configured(Map.of());
            var realProvider=DataProvider.configured(env);
            for (var node:com.credit.support.Support.NODES)
                check(realProvider.requiredTools(node.key()).equals(mockProvider.requiredTools(node.key()))
                        && realProvider.tools(node.key()).equals(mockProvider.tools(node.key())),"mode independent tools "+node.key());
            check(realProvider.requiredTools("due_diligence").size()==7,"seven required tools in real mode");
            var direct = DataProvider.configured(env).loadTool("verification","query_business_info",r);
            check(json(direct).contains("DIFFERENT-TEST-CODE"),"business credit_code preserved independently of entIdNo");
            received.clear();
            DataProvider.configured(env).loadTool("due_diligence","query_invoice_data",r);
            check(received.get("invoice_original").get("esMonths").equals(120),"business dependency accepts independent credit_code");
            received.clear();
            DataProvider.configured(env).load("due_diligence",extended);
            check(received.size()==7,"main engine still queries seven shared interfaces");
            check(received.get("invoice_original").get("esMonths").equals(120),"business establishment months feed invoice");
            check(received.get("invoice_original").get("rel_ent_names_lv1").equals(List.of("模拟关联企业甲","模拟关联企业乙","模拟关联企业丙")),"graph level-1 names feed invoice");
            check(received.get("pboc_fund_flow").get("last12MonSalesInvoiceAmountTaxSum").equals(100000000.0),"sales invoice sum feeds funding query");
            check(received.get("pboc_fund_flow").get("purchaser12MonInvoiceAmountTaxSum").equals(70000000.0),"purchase invoice sum feeds funding query");
            check(received.get("pboc_fund_flow").get("nMths").equals(6),"typed input reaches HTTP unchanged");
            var override=new LinkedHashMap<>(extended.interfaceParams());override.put("esMonths",24);override.put("last12MonSalesInvoiceAmountTaxSum",0.0);override.put("purchaser12MonInvoiceAmountTaxSum",1.0);
            DataProvider.configured(env).load("due_diligence",request(override));
            check(received.get("invoice_original").get("esMonths").equals(24),"explicit age overrides derived age");
            check(received.get("pboc_fund_flow").get("last12MonSalesInvoiceAmountTaxSum").equals(0.0),"explicit zero overrides derived amount");
            received.clear();DataProvider.configured(env).load("related_party",extended);
            check(received.keySet().equals(Set.of("element_business","element_graph","pboc_fund_flow","internal_related_legal")),"related-party doesn't secretly add invoice query");
            obj(obj(live.get("endpoints")).get("element_business")).put("request_constants",map("appId","PRIVATE_TEST_APP"));
            var debug = Map.of("DATA_PROVIDER_MODE","real","DATA_PROVIDER_DEBUG","true");
            var log = new java.io.ByteArrayOutputStream();
            var original = System.err;
            try {
                System.setErr(new java.io.PrintStream(log,true,StandardCharsets.UTF_8));
                var fields = List.of(map("idxCd","A","idxNval",0),map("idxCd","B","idxNvaL","12345.67"),
                        map("idx_cd","C","idx_nvaL",42),map("idxCd","D"));
                custom.set(map("returnCode","000000","data",map("rpList",List.of(
                        map("fnrptCodt","2025-12-31 00:00:00","fdList",fields)))));
                var finance = new BusinessDataClient(debug,live).fetchTool("industry","query_financial_data",r);
                var rows = arr(obj(finance.get("materials")).get("financial_records"));
                check(rows.size()==4 && "A".equals(obj(rows.get(0)).get("field_code"))
                        && "0".equals(str(obj(rows.get(0)).get("amount")))
                        && "12345.67".equals(str(obj(rows.get(1)).get("amount")))
                        && "42".equals(str(obj(rows.get(2)).get("amount")))
                        && obj(rows.get(3)).get("amount")==null,"financial aliases, zero and missing values");
                custom.set(json(map("returnCode","000000","data",map("staff_count",0))));
                new BusinessDataClient(debug,live).fetchTool("verification","query_business_info",request(map("entIdNo","TEST-CERT")));
                check("PRIVATE_TEST_APP".equals(received.get("element_business").get("appId")),"real constants");
                for (Object value : List.of("PRIVATE_BAD_JSON", "[]", json(map("returnCode","000000","data",map())),
                        json(map("returnCode","000001","data",map("staff_count",2))))) {
                    custom.set(value);
                    fails(() -> new BusinessDataClient(debug,live).fetchTool("verification","query_business_info",r));
                }
                check("APP".equals(received.get("element_business").get("appId")),"flat input overrides constants");
            } finally { System.setErr(original); }
            String diagnostic = log.toString(StandardCharsets.UTF_8);
            check(diagnostic.contains("财报日期=2025-12-31") && diagnostic.contains("财报科目数量=4")
                    && diagnostic.contains("有效金额数=3 非零金额数=2") && diagnostic.contains("idxNval")
                    && !diagnostic.contains("12345.67") && diagnostic.contains("请求路径=/financial_info")
                    && diagnostic.contains("response.data内部字段=[rpList]") && diagnostic.contains("at com.credit.data.BusinessDataClient"),
                    "diagnostic counts, path, keys and safe stack");
            String detail = AgentScopeAgent.modelFailureDetail(new RuntimeException("retries exhausted",
                    new java.util.concurrent.TimeoutException("Model request timeout after PT30M PRIVATE")));
            check(detail.contains("TimeoutException") && detail.contains("PT30M") && !detail.contains("PRIVATE"), "safe root cause");
            check(diagnostic.contains("HTTP 200") && diagnostic.contains("二次解析失败")
                    && !diagnostic.contains("PRIVATE") && !diagnostic.contains("TEST-CERT") && !diagnostic.contains("127.0.0.1"),"redacted diagnostics");
        }finally{server.stop(0);}
        System.out.println("PASS "+checks+" Sheet2 complete-schema and dependency assertions");
    }
}
