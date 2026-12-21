package com.credit;
import com.credit.support.Support;
import com.credit.data.DataProvider;
import com.credit.agent.Agents;
import com.credit.agent.Toolbox;

import static com.credit.support.Support.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** 本地供应商接口测试：真实 HTTP、组包/映射/单位、失败隔离、任务快照和工具路径。 */
public final class RealDataProviderTest {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }
    static void fails(Runnable action, String expected) {
        try { action.run(); throw new AssertionError("expected failure: " + expected); }
        catch (IllegalArgumentException | IllegalStateException e) {
            check(e.getMessage().contains(expected), "clear failure: " + e.getMessage());
            check(!e.getMessage().contains("SECRET"), "no leaked credentials or supplier body");
        }
    }
    static Request request(String id) { return new Request(id, "真实测试企业", "2025", "贷前尽调", "tester", "agentscope", map()); }
    static Map<String,Object> call(String endpoint) { return map("endpoint", endpoint, "response_pointer", "/data"); }
    public static void main(String[] args) throws Exception {
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var threads = Executors.newCachedThreadPool(); http.setExecutor(threads);
        var counts = new ConcurrentHashMap<String, AtomicInteger>();
        var failStatus = new AtomicInteger(0);
        var slow = new AtomicBoolean(false);
        var lastHeaders = new AtomicReference<String>();
        var lastBody = new AtomicReference<Map<String,Object>>();
        http.createContext("/", exchange -> {
            try {
                String name = exchange.getRequestURI().getPath().substring(1);
                counts.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet();
                lastHeaders.set(exchange.getRequestHeaders().getFirst("Authorization"));
                Map<String,Object> params;
                if (exchange.getRequestMethod().equals("GET")) {
                    params = map();
                    for (String part : exchange.getRequestURI().getRawQuery().split("&")) {
                        var pair = part.split("=", 2);
                        params.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8), URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
                    }
                } else params = obj(parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                lastBody.set(params);
                var r = request(str(params.get("entId")));
                Object payload;
                if (name.equals("basic")) payload = map("entId", r.companyId(), "entName", r.name());
                else if (name.equals("industry_materials")) payload = map("materials", map("industry", "真实行业"), "sourceSystem", "INTERNAL", "dataDate", "2025-12-31", "availability", map("live_external_api", true));
                else if (name.equals("financial_rows")) payload = map("company", map("company_id", r.companyId(), "company_name", r.name()), "rows", List.of(map("entId", r.companyId(), "year", "2025", "code", "SY02", "value", 123.45, "currency", "CNY")));
                else payload = DataProvider.get(name, r); // 供应商测试夹具；生产 real 路径不会使用 Mock。
                int status = failStatus.get();
                Object body = status == 3 ? map("code", "0000", "data", map("status", "error", "message", "SECRET"))
                        : map("code", status == 2 ? "SECRET" : "0000", "data", payload);
                byte[] bytes = json(body).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status == 1 ? 502 : 200, bytes.length);
                if (slow.get()) Thread.sleep(2200);
                exchange.getResponseBody().write(bytes);
            } catch (Exception ignored) { } finally { exchange.close(); }
        });
        http.start();
        var root = Files.createTempDirectory("real-provider-test-");
        // 此夹具只走整包 HTTP。按需节点不开放单工具查询，预加载节点沿用默认专用工具。
        var defaults=DataProvider.configured(Map.of());
        var config = map("connect_timeout_seconds", 10, "timeout_seconds", 30, "endpoints", map(), "providers", map());
        for (var node : NODES) {
            obj(config.get("endpoints")).put(node.key(), map("url", "${"+node.key().toUpperCase(Locale.ROOT)+"_API_URL}",
                    "method", "POST", "headers", map("Authorization", "Bearer ${BUSINESS_API_TOKEN}"),
                    "success_pointer", "/code", "success_value", "0000"));
            obj(config.get("providers")).put(node.key(), map("allowed_tools",node.onDemand()?List.of():defaults.tools(node.key()),"calls", List.of(call(node.key()))));
        }
        var endpoints = obj(config.get("endpoints"));
        String base = "http://127.0.0.1:" + http.getAddress().getPort();
        var env = new HashMap<String,String>();
        env.put("DATA_PROVIDER_MODE", "real"); env.put("BUSINESS_API_TOKEN", "SECRET");
        for (var node : NODES) {
            env.put(node.key().toUpperCase(Locale.ROOT) + "_API_URL", base + "/" + node.key());
            obj(endpoints.get(node.key())).put("request_fields", map("entId", "company_id", "entName", "company_name", "year", "report_period"));
        }
        Path file = root.resolve("interfaces.json"); env.put("DATA_PROVIDER_CONFIG", file.toString());
        try {
            write(file, json(config));
            var provider = DataProvider.configured(env);
            var request = request("REAL001");
            check(provider.real(), "explicit real mode");
            for (var node : NODES) {
                var data = provider.load(node.key(), request);
                check(data.get("data_provider_mode").equals("real"), "all nine routed via HTTP");
                check(obj(data.get("company")).get("company_id").equals("REAL001"), "correct company");
                check(counts.get(node.key()).get() == 1, "one initial request");
            }
            check("Bearer SECRET".equals(lastHeaders.get()), "env auth injected");
            check(lastBody.get().get("year").equals("2025") && lastBody.get().get("entName").equals("真实测试企业"), "request fields mapped");
            obj(provider.load("industry", request).get("company")).put("company_id", "MUTATED");
            check(obj(provider.load("industry", request).get("company")).get("company_id").equals("REAL001"), "snapshot copied");
            var toolbox = new Toolbox(node("financial"), request, provider);
            check(toolbox.call("query_financial_data", map("report_period", "2025")).get("status").equals("success"), "financial tool uses real payload");
            check(toolbox.call("calculate_financial_indicators", map("report_period", "2025")).get("status").equals("success"), "real payload retains local formula calculations");
            check(counts.get("financial").get() == 1, "precheck and tool reuse financial snapshot");
            var generic = new Toolbox(node("industry"), request, provider);
            generic.payload=provider.load("industry",request); // legacy fixture verifies source semantics; scoped tools covered by StepDataToolsTest
            check(Agents.deliveryErrors("industry", "# 行业分析\n真实测试企业：行业情况待核实。", request.name(), generic).stream().noneMatch(e -> e.contains("模拟")), "real reports do not require false mock assertion");
            var liveSources=new com.credit.report.ReportSources(generic);
            check(liveSources.mode().equals("real") && !liveSources.render("# 报告").contains("模拟数据"),"real-only disclosure");
            obj(generic.payload.get("source_metadata")).put("mock",map("status","available","is_mock",true,"label","模拟测试"));
            var mixed=new com.credit.report.ReportSources(generic);
            check(mixed.mode().equals("mixed") && mixed.render("# 报告").contains("同时使用业务接口数据和模拟数据"),"mixed disclosure");
            var related = new Toolbox(node("related_party"), request, provider);
            check(!str(related.call("get_data_source_status", map()).get("note")).contains("当前未接入"), "source status no longer hardcoded in real mode");
            DataProvider.configured(env).load("industry", request);
            check(counts.get("industry").get() == 2, "new task refetches");
            var parallelProvider = DataProvider.configured(env);
            var pool = Executors.newFixedThreadPool(3);
            try {
                var futures = new ArrayList<Future<?>>();
                for (int i = 0; i < 3; i++) futures.add(pool.submit(() -> parallelProvider.load("industry", request)));
                for (var future : futures) future.get();
            } finally { pool.shutdownNow(); }
            check(counts.get("industry").get() == 3, "parallel same packet fetched once");
            check(!DataProvider.configured(Map.of()).real(), "default mock preserved");
            check(DataProvider.get("industry", request).get("data_provider_mode").equals("mock"), "legacy entry preserved");
            fails(() -> DataProvider.configured(Map.of("DATA_PROVIDER_MODE", "wrong")), "只能");
            fails(() -> DataProvider.configured(Map.of("DATA_PROVIDER_MODE", "real")), "DATA_PROVIDER_CONFIG");
            var noAuth = new HashMap<>(env); noAuth.remove("BUSINESS_API_TOKEN");
            fails(() -> DataProvider.configured(noAuth), "BUSINESS_API_TOKEN");
            fails(() -> provider.load("industry", new Request("R", "", "2025", "贷前", "test", "agentscope", map())), "企业名称");
            failStatus.set(1);
            fails(() -> DataProvider.configured(env).load("industry", request), "HTTP 502");
            failStatus.set(2);
            fails(() -> DataProvider.configured(env).load("industry", request), "接口失败");
            failStatus.set(3);
            fails(() -> DataProvider.configured(env).load("industry", request), "接口失败");
            failStatus.set(0);
            // 两个真实接口组包 + GET 编码 + 重命名，不依赖供应商返回标准包。
            endpoints.put("basic", map("url", base + "/basic", "method", "GET", "request_fields", map("entId", "company_id", "entName", "company_name")));
            endpoints.put("industry_materials", map("url", base + "/industry_materials", "request_fields", map("entId", "company_id")));
            obj(config.get("providers")).put("industry", map("allowed_tools",List.of(),"calls", List.of(
                map("endpoint", "basic", "response_pointer", "/data", "fields", map("/company/company_id", "/entId", "/company/company_name", "/entName")),
                map("endpoint", "industry_materials", "response_pointer", "/data", "fields", map("/materials", "/materials", "/source_system", "/sourceSystem", "/as_of", "/dataDate", "/data_source_availability", "/availability")))));
            write(file, json(config));
            var multi = DataProvider.configured(env).load("industry", request);
            check(obj(multi.get("materials")).get("industry").equals("真实行业") && multi.get("source_system").equals("INTERNAL"), "multiple HTTP endpoints composed");
            check(counts.get("basic").get() == 1 && counts.get("industry_materials").get() == 1, "GET and POST both called");
            // 财务数组逐行字段映射 + 万元转元。
            endpoints.put("financial_rows", map("url", base + "/financial_rows", "request_fields", map("entId", "company_id")));
            obj(config.get("providers")).put("financial", map("allowed_tools",defaults.tools("financial"),"calls", List.of(map("endpoint", "financial_rows", "response_pointer", "/data", "fields", map("/company", "/company"), "arrays", List.of(map("source", "/rows", "target", "/records", "fields", map("/company_id", "/entId", "/report_period", "/year", "/field_code", "/code", "/amount", "/value", "/currency", "/currency"), "scales", map("/amount", 10000)))))));
            write(file, json(config));
            var mapped = DataProvider.configured(env).load("financial", request);
            check(((Number)obj(arr(mapped.get("records")).get(0)).get("amount")).doubleValue() == 1234500, "array fields and unit conversion");
            var item = obj(arr(obj(obj(config.get("providers")).get("industry")).get("calls")).get(0));
            obj(item.get("fields")).put("/bad", "/missing"); write(file, json(config));
            fails(() -> DataProvider.configured(env).load("industry", request), "接口失败");
            obj(item.get("fields")).remove("/bad");
            config.put("timeout_seconds", 1); write(file, json(config)); slow.set(true);
            long start = System.nanoTime();
            fails(() -> DataProvider.configured(env).load("industry", request), "接口失败");
            check((System.nanoTime() - start)/1e9 < 2, "timeout covers slow response body");
            slow.set(false);
            var app = new Main(root.resolve("jobs"), env);
            try {
                fails(() -> app.create(new Request("REAL001", "真实测试企业", "2025", "贷前", "test", "offline", map())), "agentscope");
                check(app.jobs.isEmpty(), "invalid real offline request rejected before job creation");
            } finally { app.runner.shutdownNow(); }
            System.out.println("PASS " + checks + " real-data integration checks");
        } finally { http.stop(0); threads.shutdownNow(); }
    }
}
