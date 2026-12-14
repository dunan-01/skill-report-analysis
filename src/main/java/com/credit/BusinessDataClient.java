package com.credit;

import static com.credit.Support.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/** 仅由服务端配置控制地址和鉴权；模型及调查请求不能指定 URL。无自动重试或 Mock 回退。 */
final class BusinessDataClient {
    private final Map<String, String> env;
    private final Map<String, Object> endpoints;
    private final Map<String, Object> providers;
    private final Map<String, Object> tools;
    private final HttpClient http;
    private final int timeout;
    private final boolean real;
    private final ThreadLocal<List<Object>> queryTrace = new ThreadLocal<>();
    private final Map<String, JsonNode> derivedSnapshots = new java.util.concurrent.ConcurrentHashMap<>();
    private static String subject(Request r) { return json(r.context())+json(r.interfaceParams()); }
    private final Map<String, JsonNode> endpointSnapshots = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, java.util.concurrent.atomic.AtomicInteger> endpointLoads = new java.util.concurrent.ConcurrentHashMap<>();
    boolean real() { return real; }
    int endpointLoadCount(String name) { return endpointLoads.getOrDefault(name, new java.util.concurrent.atomic.AtomicInteger()).get(); }
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*)}");

    static BusinessDataClient configured(Map<String, String> env) {
        String mode = env.getOrDefault("DATA_PROVIDER_MODE", "mock").strip();
        if (!Set.of("mock", "real").contains(mode)) throw new IllegalArgumentException("DATA_PROVIDER_MODE 只能是 mock 或 real");
        try {
            String file = env.getOrDefault("DATA_PROVIDER_CONFIG", "");
            if (mode.equals("real") && file.isBlank()) throw new IllegalArgumentException("真实数据模式须配置 DATA_PROVIDER_CONFIG");
            String config = file.isBlank() ? resource("data-provider.internal.json") : Files.readString(Path.of(file));
            return new BusinessDataClient(env, obj(parse(config)));
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("无法读取业务数据接口配置文件");
        }
    }

    BusinessDataClient(Map<String, String> env, Map<String, Object> config) {
        this.env = Map.copyOf(env);
        real = "real".equals(env.getOrDefault("DATA_PROVIDER_MODE", "mock").strip());
        endpoints = obj(config.get("endpoints"));
        providers = obj(config.get("providers"));
        tools = obj(config.get("tools"));
        for (var node : NODES) {
            var provider = obj(providers.get(node.key()));
            if (!"on_demand".equals(provider.get("execution"))) continue;
            var allowed = tools(node.key());
            var required = requiredTools(node.key());
            if (!allowed.containsAll(required)) throw new IllegalArgumentException("required_tools必须包含在allowed_tools内："+node.key());
            for (String tool : allowed) {
                String endpoint = str(obj(tools.get(tool)).get("endpoint"));
                if (!endpoints.containsKey(endpoint) || arr(provider.get("calls")).stream().noneMatch(v -> endpoint.equals(obj(v).get("endpoint"))))
                    throw new IllegalArgumentException("工具未映射到本技能接口："+tool);
            }

        }
        timeout = positive(config.getOrDefault("timeout_seconds", 30), 300);
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(
                positive(config.getOrDefault("connect_timeout_seconds", 10), 120)))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        for (var node : NODES) {
            var provider = obj(providers.get(node.key()));
            if (arr(provider.get("calls")).isEmpty()) throw new IllegalArgumentException("未配置数据包：" + node.key());
            for (Object call : arr(provider.get("calls"))) {
                if (Boolean.FALSE.equals(obj(call).get("enabled"))) continue;
                String name = str(obj(call).get("endpoint"));
                var endpoint = obj(endpoints.get(name));
                if (endpoint.isEmpty()) throw new IllegalArgumentException("接口配置不存在：" + name);
                if (real) {
                    if (Boolean.FALSE.equals(endpoint.get("contract_confirmed")))
                        throw new IllegalArgumentException("接口入参及字段契约仍为占位，请确认后再启用真实调用：" + name);
                    if ("mock_only".equals(obj(call).get("mapping_status")))
                        throw new IllegalArgumentException("技能接口映射仍为Mock占位：" + node.key() + "/" + name);
                    uri(endpoint);
                    obj(endpoint.get("headers")).values().forEach(v -> expand(str(v)));
                } else if (str(endpoint.get("mock_resource")).isBlank()) {
                    throw new IllegalArgumentException("接口缺少Mock响应资源：" + name);
                }
                if (!Set.of("GET", "POST").contains(str(endpoint.getOrDefault("method", "POST"))))
                    throw new IllegalArgumentException("业务接口仅支持 GET/POST：" + name);
            }
        }
    }
    private static int positive(Object value, int max) {
        int n = Integer.parseInt(str(value));
        if (n < 1 || n > max) throw new IllegalArgumentException("业务接口超时配置超出范围");
        return n;
    }
    private String expand(String value) {
        var m = VARIABLE.matcher(value);
        var out = new StringBuffer();
        while (m.find()) {
            String replacement = env.get(m.group(1));
            if (replacement == null || replacement.isBlank()) throw new IllegalArgumentException("缺少业务接口环境变量：" + m.group(1));
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }
    private URI uri(Map<String, Object> endpoint) {
        URI uri = URI.create(expand(str(endpoint.get("url"))));
        if (!Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getFragment() != null)
            throw new IllegalArgumentException("业务接口地址须为 http/https，不能包含凭证或 fragment");
        return uri;
    }
    List<String> tools(String key) { return arr(obj(providers.get(key)).get("allowed_tools")).stream().map(Support::str).toList(); }
    List<String> requiredTools(String key) { return arr(obj(providers.get(key)).get("required_tools")).stream().map(Support::str).distinct().toList(); }
    String toolDescription(String name) { return str(obj(tools.get(name)).get("description")); }
    Map<String,Object> fetchTool(String key, String tool, Request request) {
        if (!tools(key).contains(tool)) throw new IllegalArgumentException("当前技能不允许调用工具："+tool);
        String endpoint = str(obj(tools.get(tool)).get("endpoint"));
        var calls = arr(obj(providers.get(key)).get("calls")).stream()
                .filter(v -> endpoint.equals(obj(v).get("endpoint"))).toList();
        if (calls.size()!=1) throw new IllegalArgumentException("工具接口映射缺失或重复："+tool);
        var strictCalls = new ArrayList<Object>();
        var call = new LinkedHashMap<>(obj(calls.get(0)));
        if (Boolean.FALSE.equals(call.get("enabled"))) throw new IllegalArgumentException("接口已禁用："+endpoint);
        call.put("required", true); strictCalls.add(call);
        queryTrace.set(new ArrayList<>());
        try {
            var result = fetch(key, request, strictCalls, true);
            result.put("query_trace",List.copyOf(queryTrace.get()));
            return result;
        } finally { queryTrace.remove(); }
    }
    Map<String, Object> fetch(String key, Request request) {
        return fetch(key, request, arr(obj(providers.get(key)).get("calls")), false);
    }
    private Map<String,Object> fetch(String key, Request request, List<Object> calls, boolean lazyDependencies) {
        if (real && request.companyName().isBlank()) throw new IllegalArgumentException("真实数据模式须提供企业名称");
        var out = map();
        var provider = obj(providers.get(key));
        boolean assemble = "skill_materials".equals(provider.get("assembly"));
        var sourceMetadata = map();
        for (Object entry : calls) {
            var call = obj(entry);
            if (Boolean.FALSE.equals(call.get("enabled"))) continue;
            String endpointName = str(call.get("endpoint"));
            var endpoint = obj(endpoints.get(endpointName));
            try {
                var contribution = map();
                JsonNode response = response(endpointName, endpoint, request, lazyDependencies ? new HashSet<>() : null);
                String statusPath = str(endpoint.get("success_pointer"));
                if (!statusPath.isEmpty() && !Objects.equals(read(response, statusPath), endpoint.get("success_value")))
                    throw new IllegalArgumentException("业务状态不是成功");
                String root = str(call.getOrDefault("response_pointer", endpoint.getOrDefault("response_pointer", "")));
                Object payload = read(response, root);
                Object supplierCertificate=obj(payload).get("credit_code");
                if(!str(endpoint.get("adapter")).isBlank() && supplierCertificate!=null && !str(supplierCertificate).isBlank() && !"-9999".equals(str(supplierCertificate)) && !Objects.equals(supplierCertificate,request.interfaceParams().getOrDefault("entIdNo",!real?"MOCK-ENT-CERT":"")))throw new IdentityFailure();
                String rawStatus=str(obj(payload).get("status")).toLowerCase(Locale.ROOT);
                if(Set.of("error","failed","failure","not_found","no_data").contains(rawStatus)) throw new IllegalArgumentException("业务接口返回失败状态");
                if(!str(endpoint.get("adapter")).isBlank() && obj(payload).containsKey("entIdNo") && !Objects.equals(obj(payload).get("entIdNo"),request.interfaceParams().get("entIdNo"))) throw new IdentityFailure();
                if (!str(endpoint.get("adapter")).isBlank() && response.at("/response/is_mock").asBoolean(false)) obj(payload).put("is_mock",true);
                if (obj(obj(payload).get("company")).containsKey("company_id") && !request.companyId().equals(str(obj(obj(payload).get("company")).get("company_id")))) throw new IdentityFailure();
                if (!str(endpoint.get("adapter")).isBlank()) payload = InterfaceAdapters.adapt(endpointName, obj(payload), request, !real, endpoint);
                String status = str(obj(payload).get("status")).toLowerCase(Locale.ROOT);
                if (Set.of("error", "failed", "failure", "not_found", "no_data").contains(status))
                    throw new IllegalArgumentException("业务接口返回失败状态");
                var identity = obj(obj(payload).get("company"));
                if (!identity.isEmpty() && !request.companyId().equals(str(identity.get("company_id"))))
                    throw new IdentityFailure();
                var mapping = obj(call.get("fields"));
                if (mapping.isEmpty() && arr(call.get("arrays")).isEmpty()) {
                    if (!(payload instanceof Map)) throw new IllegalArgumentException("接口数据包必须是 JSON 对象");
                    merge(contribution, obj(payload));
                } else {
                    JsonNode data = Support.JSON.valueToTree(payload);
                    for (var field : mapping.entrySet()) put(contribution, field.getKey(), read(data, str(field.getValue())));
                    for (Object arrayValue : arr(call.get("arrays"))) {
                        var array = obj(arrayValue);
                        Object rows = read(data, str(array.get("source")));
                        if (!(rows instanceof List)) throw new IllegalArgumentException("映射来源不是数组");
                        var result = new ArrayList<>();
                        for (Object row : arr(rows)) {
                            var mapped = map();
                            JsonNode rowNode = Support.JSON.valueToTree(row);
                            obj(array.get("fields")).forEach((target, source) -> put(mapped, target, read(rowNode, str(source))));
                            for (var scale : obj(array.get("scales")).entrySet()) {
                                Object amount = read(Support.JSON.valueToTree(mapped), scale.getKey());
                                if (amount != null) {
                                    if (!(amount instanceof Number) || !(scale.getValue() instanceof Number))
                                        throw new IllegalArgumentException("金额转换须使用数字");
                                    replace(mapped, scale.getKey(), new java.math.BigDecimal(str(amount))
                                            .multiply(new java.math.BigDecimal(str(scale.getValue()))));
                                }
                            }
                            result.add(mapped);
                        }
                        put(contribution, str(array.get("target")), result);
                    }
                }
                var merged = obj(parse(json(out)));
                merge(merged, contribution);
                out.clear(); out.putAll(merged);
                if (!str(endpoint.get("adapter")).isBlank()) derivedSnapshots.put(subject(request)+"\n"+endpointName,Support.JSON.valueToTree(obj(payload).get("raw_response")));
                if (assemble) sourceMetadata.put(endpointName, map(
                        "label", endpoint.getOrDefault("label", endpointName), "status", "available",
                        "is_mock", !real || Boolean.TRUE.equals(obj(payload).get("is_mock")), "source_system", obj(payload).get("source_system"),
                        "as_of", obj(payload).get("as_of"),
                        "field_descriptions", obj(payload).getOrDefault("field_descriptions", map()),
                        "raw_response", obj(payload).get("raw_response"), "scope_note", obj(payload).get("scope_note"),
                        "unresolved_fields",obj(payload).getOrDefault("unresolved_fields",List.of()),"contract_issues",endpoint.getOrDefault("contract_issues",List.of()),
                        "contract_source",endpoint.get("contract_source")));
            } catch (IdentityFailure mismatch) {
                throw new IllegalArgumentException("接口返回其他企业的数据，已停止：" + endpointName);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("业务接口请求已取消：" + endpointName);
            } catch (Exception e) {
                String safe = "业务数据接口失败：" + key + "/" + endpointName
                        + "（" + (e instanceof IllegalArgumentException ? "业务状态或字段不符合配置" : "网络、超时或响应读取失败") + "）";
                // 未声明required的旧配置保持失败即停止；可选源只记录本次失败，不生成预置缺口清单。
                if (!assemble || !Boolean.FALSE.equals(call.get("required"))) throw new IllegalStateException(safe);
                sourceMetadata.put(endpointName, map("label", endpoint.getOrDefault("label", endpointName),
                        "status", "unavailable", "is_mock", !real, "reason", safe));
            }
        }
        if (assemble) {
            out.putIfAbsent("company", map("company_id", request.companyId(), "company_name", request.name(),
                    "identity_source", "request_context"));
            if (!Set.of("financial", "related_party").contains(key)) out.putIfAbsent("materials", map());
            if (key.equals("related_party")) {
                out.putIfAbsent("customer_info", map()); out.putIfAbsent("equity_graph", map());
                out.putIfAbsent("transactions", List.of());
                var parties = new ArrayList<>(arr(out.get("related_parties")));
                parties.addAll(arr(out.get("internal_related_legal")));
                out.put("related_parties", parties.stream().distinct().toList());
            }
            var availability = map();
            sourceMetadata.forEach((name, value) -> availability.put(name, "available".equals(obj(value).get("status"))));
            availability.put("mock_interface", sourceMetadata.values().stream().anyMatch(v -> Boolean.TRUE.equals(obj(v).get("is_mock"))));
            availability.put("live_external_api", real);
            out.put("data_source_availability", availability);
            out.put("source_metadata", sourceMetadata);
            out.putIfAbsent("source_system", sourceMetadata.values().stream().map(v -> str(obj(v).get("source_system")))
                    .filter(v -> !v.isBlank()).distinct().collect(java.util.stream.Collectors.joining(", ")));
        }
        validate(key, request, out);
        out.put("data_provider_mode", real ? "real" : "mock");
        return out;
    }
    private static final class IdentityFailure extends IllegalArgumentException {}
    /** 同一任务、接口及请求参数共享响应，避免多个技能重复读取同一财报或工商快照。 */
    private JsonNode response(String name, Map<String, Object> endpoint, Request request) throws Exception {
        return response(name, endpoint, request, new HashSet<>());
    }
    private JsonNode response(String name, Map<String,Object> endpoint, Request request, Set<String> visiting) throws Exception {
        if (visiting != null && !visiting.add(name)) throw new IllegalArgumentException("接口入参依赖存在循环："+name);
        try {
        if (visiting != null) for (var entry : obj(endpoint.get("request_from_endpoint")).entrySet()) {
            if (request.interfaceParams().get(entry.getKey()) != null && !str(request.interfaceParams().get(entry.getKey())).isBlank()) continue;
            String dependency = str(obj(entry.getValue()).get("endpoint"));
            if (derivedSnapshots.containsKey(subject(request)+"\n"+dependency)) continue;
            var dependencyConfig = obj(endpoints.get(dependency));
            var raw = response(dependency, dependencyConfig, request, visiting);
            String statusPath = str(dependencyConfig.get("success_pointer"));
            if (!statusPath.isEmpty() && !Objects.equals(read(raw,statusPath),dependencyConfig.get("success_value")))
                throw new IllegalArgumentException("前置接口业务状态失败："+dependency);
            var payload = obj(read(raw,str(dependencyConfig.getOrDefault("response_pointer",""))));
            var adapted = InterfaceAdapters.adapt(dependency,payload,request,!real,dependencyConfig);
            Object certificate = payload.get("credit_code");
            if (certificate!=null && !str(certificate).isBlank() && !str(certificate).equals("-9999") &&
                    !Objects.equals(certificate,request.interfaceParams().getOrDefault("entIdNo",!real?"MOCK-ENT-CERT":"")))
                throw new IdentityFailure();
            derivedSnapshots.put(subject(request)+"\n"+dependency,Support.JSON.valueToTree(adapted.get("raw_response")));
        }
        } finally { if (visiting != null) visiting.remove(name); }

        var resolved = new LinkedHashMap<>(endpoint);
        var defaults = new LinkedHashMap<String,Object>();
        if (!real) defaults.putAll(obj(endpoint.get("mock_request_defaults")));
        obj(endpoint.get("request_default_env")).forEach((k,v)->{if(!str(env.get(str(v))).isBlank()) defaults.put(k,env.get(str(v)));});
        for(var e:obj(endpoint.get("request_from_endpoint")).entrySet()) {
            var dep=obj(e.getValue());
            JsonNode prior=derivedSnapshots.get(subject(request)+"\n"+str(dep.get("endpoint")));
            if(prior!=null) {JsonNode v=prior.at(str(dep.get("pointer")));if(!v.isMissingNode() && !v.isNull() && !InterfaceContracts.isSentinel(obj(endpoints.get(str(dep.get("endpoint")))),str(dep.get("pointer")).replaceFirst("^/",""),Support.JSON.convertValue(v,Object.class)))defaults.put(e.getKey(),Support.JSON.convertValue(v,Object.class));}
        }
        resolved.put("resolved_defaults",defaults);
        Map<String, Object> body = requestBody(resolved, request);
        String cacheKey = name + "\n" + json(body);
        try {
            boolean[] loaded = {false};
            var result = endpointSnapshots.computeIfAbsent(cacheKey, ignored -> {
                loaded[0] = true;
                endpointLoads.computeIfAbsent(name, k -> new java.util.concurrent.atomic.AtomicInteger()).incrementAndGet();
                try {
                    if (real) {
                        JsonNode response=send(endpoint, body);
                        if(Boolean.TRUE.equals(endpoint.get("allow_unwrapped_response")) && !response.has("response")) response=Support.JSON.valueToTree(map("response",Support.JSON.convertValue(response,Object.class)));
                        return response;
                    }
                    var fixture = obj(DataProvider.bind(parse(resource(str(endpoint.get("mock_resource")))), request));
                    fixture.put("request", body.getOrDefault("request", body));
                    if(name.equals("element_business")) {
                        var raw=obj(fixture.get("response"));
                        raw.put("credit_code",obj(body.getOrDefault("request",body)).get("entIdNo"));
                        raw.put("employerName",request.name());
                    }
                    return Support.JSON.valueToTree(fixture);
                } catch (Exception e) { throw new EndpointFailure(e); }
            });
            if (queryTrace.get()!=null) queryTrace.get().add(map("endpoint",name,"source",loaded[0]?"interface":"cache"));
            return result;
        } catch (EndpointFailure e) {
            if (e.getCause() instanceof InterruptedException interrupted) throw interrupted;
            throw e;
        }
    }
    private static final class EndpointFailure extends RuntimeException { EndpointFailure(Exception cause) { super(cause); } }
    static Map<String, Object> requestBody(Map<String, Object> endpoint, Request request) {
        var params = new LinkedHashMap<>(obj(endpoint.get("resolved_defaults")));
        params.putAll(obj(endpoint.get("request_constants")));
        var context = request.context(); context.put("user_materials", request.materials());
        if (!str(endpoint.get("adapter")).isBlank()) context.put("company_name",request.name());
        context.put("interface_params",request.interfaceParams());
        var fields = obj(endpoint.get("request_fields"));
        if (fields.isEmpty()) params.putAll(request.context());
        else for (var field : fields.entrySet()) {
            String name = str(field.getValue());
            if(name.startsWith("interface_params.")) {
                Object value=request.interfaceParams().get(name.substring(17));
                if(value!=null && !str(value).isBlank())params.put(field.getKey(),value);
            } else {
                if (!context.containsKey(name)) throw new IllegalArgumentException("未知请求字段");
                params.put(field.getKey(), context.get(name));
            }
        }
        for(Object f:arr(endpoint.get("required_request_fields"))) if(!params.containsKey(str(f))||str(params.get(str(f))).isBlank()) throw new IllegalArgumentException("缺少接口参数："+str(f));
        InterfaceContracts.validate(params,obj(endpoint.get("request_field_specs")),false);
        String wrapper = str(endpoint.get("request_wrapper"));
        return wrapper.isBlank() ? params : map(wrapper, params);
    }
    private JsonNode send(Map<String, Object> endpoint, Map<String, Object> params) throws Exception {
        URI uri = uri(endpoint);
        String method = str(endpoint.getOrDefault("method", "POST"));
        if (method.equals("GET")) {
            String query = params.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(str(e.getValue())))
                    .collect(java.util.stream.Collectors.joining("&"));
            if (!query.isEmpty()) uri = URI.create(uri + (uri.getRawQuery() == null ? "?" : "&") + query);
        }
        var builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(timeout))
                .header("Accept", "application/json");
        obj(endpoint.get("headers")).forEach((k, v) -> builder.header(k, expand(str(v))));
        if (method.equals("GET")) builder.GET();
        else builder.header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(json(params), StandardCharsets.UTF_8));
        var pending = http.sendAsync(builder.build(), info -> new LimitedBody());
        HttpResponse<byte[]> response;
        try {
            response = pending.get(timeout, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            pending.cancel(true);
            throw new java.net.http.HttpTimeoutException("业务接口请求超时");
        } catch (InterruptedException e) {
            pending.cancel(true);
            throw e;
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalArgumentException("HTTP 状态异常");
        return Support.JSON.readTree(response.body());
    }
    /** 限制正文大小，由 sendAsync 的总体截止时间覆盖整个响应下载。 */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        java.util.concurrent.Flow.Subscription subscription;
        int bytes;
        public java.util.concurrent.CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        public void onSubscribe(java.util.concurrent.Flow.Subscription s) { subscription = s; delegate.onSubscribe(s); }
        public void onNext(List<java.nio.ByteBuffer> items) {
            for (var item : items) {
                bytes += item.remaining();
                if (bytes > 16 * 1024 * 1024) {
                    subscription.cancel();
                    delegate.onError(new IllegalArgumentException("业务接口响应超过 16MiB"));
                    return;
                }
            }
            delegate.onNext(items);
        }
        public void onError(Throwable t) { delegate.onError(t); }
        public void onComplete() { delegate.onComplete(); }
    }
    private static void replace(Map<String, Object> out, String pointer, Object value) {
        String[] parts = pointer.substring(1).split("/", -1);
        Map<String, Object> current = out;
        for (int i = 0; i < parts.length - 1; i++) current = obj(current.get(parts[i].replace("~1", "/").replace("~0", "~")));
        current.put(parts[parts.length - 1].replace("~1", "/").replace("~0", "~"), value);
    }
    private static String encode(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
    /** RFC 6901 JSON Pointer；数组支持索引，整数组可直接复制，逐行转换由独立业务适配方法扩展。 */
    private static Object read(JsonNode node, String pointer) {
        JsonNode value = node == null ? null : node.at(pointer);
        if (value == null || value.isMissingNode()) throw new IllegalArgumentException("配置的返回字段不存在");
        return Support.JSON.convertValue(value, Object.class);
    }
    private static void put(Map<String, Object> out, String pointer, Object value) {
        if (!pointer.startsWith("/") || pointer.endsWith("/")) throw new IllegalArgumentException("目标字段须为 JSON Pointer");
        String[] parts = pointer.substring(1).split("/", -1);
        Map<String, Object> current = out;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].replace("~1", "/").replace("~0", "~");
            if (i == parts.length - 1) {
                if (current.containsKey(part)) throw new IllegalArgumentException("多个接口字段映射冲突");
                current.put(part, value);
            } else {
                if (!current.containsKey(part)) current.put(part, map());
                if (!(current.get(part) instanceof Map)) throw new IllegalArgumentException("字段映射冲突");
                current = obj(current.get(part));
            }
        }
    }
    private static void merge(Map<String, Object> out, Map<String, Object> source) {
        for (var entry : source.entrySet()) {
            if (out.get(entry.getKey()) instanceof Map && entry.getValue() instanceof Map)
                merge(obj(out.get(entry.getKey())), obj(entry.getValue()));
            else if (out.containsKey(entry.getKey())) throw new IllegalArgumentException("多个接口数据包字段冲突");
            else out.put(entry.getKey(), entry.getValue());
        }
    }
    private static void validate(String key, Request request, Map<String, Object> out) {
        var company = obj(out.get("company"));
        if (!request.companyId().equals(str(company.get("company_id"))) || str(company.get("company_name")).isBlank())
            throw new IllegalArgumentException("真实接口企业标识缺失或与调查企业不一致：" + key);
        if (key.equals("financial")) {
            if (!(out.get("records") instanceof List)) throw new IllegalArgumentException("缺少财务 records 数组");
            Set<String> unique = new HashSet<>();
            for (Object value : arr(out.get("records"))) {
                var row = obj(value);
                if (!request.companyId().equals(str(row.get("company_id")))
                        || !str(row.get("report_period")).matches("[0-9]{4}")
                        || str(row.get("field_code")).isBlank()
                        || !(row.get("amount") == null || row.get("amount") instanceof Number)
                        || !unique.add(str(row.get("report_period")) + ":" + str(row.get("field_code"))))
                    throw new IllegalArgumentException("财务科目格式、企业或唯一性不符合契约");
                if (row.get("currency") != null && !"CNY".equals(row.get("currency")))
                    throw new IllegalArgumentException("财务金额须先统一为人民币元");
            }
        } else if (key.equals("related_party")) {
            for (String field : List.of("customer_info", "equity_graph", "data_source_availability"))
                if (!(out.get(field) instanceof Map)) throw new IllegalArgumentException("关联交易数据包缺少对象：" + field);
            for (String field : List.of("related_parties", "transactions"))
                if (!(out.get(field) instanceof List)) throw new IllegalArgumentException("关联交易数据包缺少数组：" + field);
        } else if (!(out.get("materials") instanceof Map)) throw new IllegalArgumentException("技能数据包缺少 materials：" + key);
    }
}
