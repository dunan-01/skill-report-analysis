package com.credit;

import static com.credit.Support.map;
import com.credit.Support.Request;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** HTTP 入口。启动嵌入式 HTTP 服务器（JDK 内置 com.sun.net.httpserver），
 *  接收 POST /api/jobs 创建调查任务，GET 轮询/SSE 事件流/下载报告。也支持 CLI 模式。 */
public final class Main {

    /** 任务池，key=jobId（32 位 hex），单线程顺序执行 */
    final Map<String, Job> jobs;

    /** 后台单线程调查执行器 */
    final ExecutorService runner;
    final JobStore jobStore;
    final LibraryStore libraryStore;
    final String publicBaseUrl;
    final java.util.concurrent.Semaphore pdfSlots = new java.util.concurrent.Semaphore(2);
    final java.util.concurrent.Semaphore qaSlots = new java.util.concurrent.Semaphore(2);

    /** runs/ 输出目录 */
    final Path root;

    /** 从 .env 文件读入的环境变量 */
    final Map<String, String> env;

    Main(Path root, Map<String, String> env) {
        this.jobs = new ConcurrentHashMap<>();
        this.runner = Executors.newSingleThreadExecutor();
        this.root = root;
        this.env = Map.copyOf(env);
        new ModelRuntime(env);
        DataProvider.configured(env); // 启动即校验接口配置，不发起网络请求。
        this.publicBaseUrl = validatePublicBaseUrl(env.getOrDefault("PUBLIC_BASE_URL", ""));
        this.jobStore = new JobStore(root);
        this.libraryStore = new LibraryStore(root);
        for (var job : jobStore.load()) jobs.put(job.id,job);
    }

    static final Set<String> TERMINAL = Set.of("succeeded","failed","partial","limited","cancelled");

    synchronized Submission resume(Job source,String agent,String step) {
        if (!TERMINAL.contains(source.status) || !"agentscope".equals(source.r.mode()))
            throw new IllegalStateException("当前任务不能续跑");
        if (!source.providerMode.isEmpty() && !source.providerMode.equals(env.getOrDefault("DATA_PROVIDER_MODE","mock").strip()))
            throw new IllegalStateException("数据模式已切换，请重新录入调查");
        if (!agent.isBlank()) {
            var node = Support.node(agent);
            if (!step.isEmpty() && (!Skills.onDemand(agent) || Skills.steps(node).stream().noneMatch(t->t.id().equals(step))))
                throw new IllegalArgumentException("该智能体不支持指定的步骤");
        } else if (!step.isEmpty()) throw new IllegalArgumentException("请指定智能体");
        return start(source.r,"",source,agent,step);
    }

    synchronized void cancel(Job job) {
        if (TERMINAL.contains(job.status)) return;
        job.stop = true;
        if (job.worker!=null) job.worker.interrupt();
    }

    record Submission(Job job, boolean reused) {}

    synchronized Job create(Request r) { return submit(r, "").job(); }

    /** Same investigation execution as before; request_id identifies a credit-system submission. */
    synchronized Submission submit(Request r, String requestId) {
        if ("real".equals(env.getOrDefault("DATA_PROVIDER_MODE", "mock").strip())
                && ("offline".equals(r.mode()) || r.companyName().isBlank()))
            throw new IllegalArgumentException("真实数据模式须使用 agentscope 模式并提供企业名称。");
        if (!requestId.isEmpty()) {
            var existing=jobs.values().stream().filter(j->requestId.equals(j.requestId)).findFirst().orElse(null);
            if (existing!=null) {
                if(!existing.r.equals(r))throw new IllegalArgumentException("request_id 已用于其他调查参数，请使用新的 request_id。");
                return new Submission(existing,true);
            }
        }
        return start(r,requestId,null,"","");
    }

    private Submission start(Request r,String requestId,Job source,String agent,String step) {
        if ("real".equals(env.getOrDefault("DATA_PROVIDER_MODE","mock").strip()) && r.companyName().isBlank())
            throw new IllegalArgumentException("真实数据模式需要企业名称");
        if (jobs.values().stream().anyMatch(j -> Set.of("queued", "running").contains(j.status))) {
            throw new IllegalStateException("已有调查进行中，请等待完成后再提交。");
        }
        var j = new Job(UUID.randomUUID().toString().replace("-", ""),r,root,Support.now(),requestId);
        j.providerMode=env.getOrDefault("DATA_PROVIDER_MODE","mock").strip();
        if (source!=null) {
            j.parentId=source.id;
            j.trail.parent=source.trail.root;
            j.trail.retryAgent=agent;
            j.trail.retryStep=step;
            j.trail.emit("system","resume","running","核对断点后续跑","source_job",source.id,
                    "retry_agent",agent,"retry_step",step);
        }
        jobStore.save(j);
        jobs.put(j.id,j);
        runner.submit(() -> {
            String status="failed";
            try {
                synchronized (this) {
                    j.worker=Thread.currentThread();
                    if (j.stop) throw new InterruptedException();
                    j.status="running";
                }
                jobStore.save(j);
                j.artifacts=Analysis.run(r,j.trail,env);
                status=j.trail.outcome;
            } catch (Exception e) {
                if (!j.stop) System.err.println("["+j.id+"] "+Support.redact(Support.str(e.getMessage())));
            } finally {
                synchronized (this) {
                    j.worker=null;
                    if (j.stop) { status="cancelled"; Thread.interrupted(); }
                    j.finished=Support.now();
                    j.error=switch(status) {
                        case "failed" -> "调查未完成，请检查服务终端及任务审计记录。";
                        case "cancelled" -> "调查已停止，可从已保存的断点继续。";
                        case "limited" -> "报告包含受限结论，须人工复核。";
                        case "partial" -> "部分分支未交付，已有报告仅供复核。";
                        default -> null;
                    };
                    j.status=status;
                }
                if ("succeeded".equals(status)) {
                    try { libraryStore.archiveJob(j); }
                    catch (Exception libraryError) { System.err.println("["+j.id+"] 资料库归档失败，请检查调查输出目录写权限。"); }
                }
                if (j.stop) {
                    j.artifacts=Map.of();
                    try {
                        Support.write(j.trail.root.resolve("summary.json"),Support.json(map("run_id",j.id,
                                "status","cancelled","finished_at",j.finished,"model_usage",j.trail.runtime.snapshot())));
                    } catch (java.io.UncheckedIOException failure) {
                        System.err.println("["+j.id+"] 取消摘要写入失败");
                    }
                }
                try {
                    j.trail.emit("system","job",status,j.error==null?"调查完成":j.error);
                    jobStore.save(j);
                } catch(Exception persistence){System.err.println("["+j.id+"] 任务状态保存失败，请检查调查目录写权限。");}
                synchronized (j.trail) { j.trail.notifyAll(); }
            }
        });
        return new Submission(j,false);
    }

    static String validatePublicBaseUrl(String value) {
        value=value.strip().replaceAll("/+$", "");
        if(value.isEmpty())return "";
        var uri=URI.create(value);
        if(!Set.of("http","https").contains(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null
                ||uri.getQuery()!=null||uri.getFragment()!=null||!(uri.getPath()==null||uri.getPath().isEmpty()))
            throw new IllegalArgumentException("PUBLIC_BASE_URL 须为浏览器可访问的 http/https 服务根地址，不含路径、凭证或查询参数。");
        return value;
    }
    String baseUrl(HttpExchange exchange) {
        if(!publicBaseUrl.isEmpty())return publicBaseUrl;
        String host=exchange.getRequestHeaders().getFirst("Host");
        return validatePublicBaseUrl("http://"+(host==null?exchange.getLocalAddress().getHostString()+":"+exchange.getLocalAddress().getPort():host));
    }
    Map<String,Object> submissionResponse(HttpExchange exchange,Submission submission) {
        var j=submission.job();String base=baseUrl(exchange),api=base+"/api/jobs/"+j.id;
        return map("id",j.id,"job_id",j.id,"request_id",j.requestId,"status",j.status,"reused",submission.reused(),
                "workbench_url",base+"/workbench/"+j.id,"status_url",api,"events_url",api+"/events");
    }

    /** 构建任务状态快照（含 workflow、节点列表、报告 URL） */
    Map<String, Object> snapshot(Job j) {
        var result = (Map<String, Object>) map(
            "id", j.id,
            "status", j.status,
            "parent_id",j.parentId,
            "can_resume",TERMINAL.contains(j.status) && "agentscope".equals(j.r.mode()),
            "can_cancel",!TERMINAL.contains(j.status) && !j.stop,
            "mode", j.r.mode(),
            "request_id", j.requestId,
            "workbench_url", "/workbench/"+j.id,
            "summary", j.r.context(),
            "started_at", j.started,
            "workflow", Skills.workflows(),
            "nodes", Support.NODES.stream().map(n -> map(
                "key", n.key(),
                "label", n.label(),
                "upstream", n.upstream(),
                "analysis_label", Skills.analysisLabel(n.key()),
                "focus", Skills.focus(n.key()),
                "restart_steps", Skills.onDemand(n.key()) && TERMINAL.contains(j.status)
                        ? Skills.steps(n).stream().collect(java.util.stream.Collectors.toMap(Skills.Step::id, Skills.Step::label,
                            (a,b)->a,java.util.LinkedHashMap::new)) : map(),
                "step_details", Skills.stepDetails(n)
            )).toList(),
            "audit_url", "/api/jobs/" + j.id + "/audit",
            "event_count", j.trail.after(0).size()
        );
        if (j.finished != null) {
            result.put("finished_at", j.finished);
        }
        if (j.error != null) {
            result.put("error", j.error);
        }
        if (Set.of("partial","limited").contains(j.status)) {
            var drafts=map();
            for (var n:Support.NODES) if (j.artifacts.containsKey(n.key()))
                drafts.put(n.key(),"/api/jobs/"+j.id+"/reports/"+n.key());
            result.put("drafts",drafts);
            result.put("requires_manual_review",true);
        }
        if ("succeeded".equals(j.status)) {
            var reports = (Map<String, Object>) map();
            reports.put("html", "/api/jobs/" + j.id + "/reports/html");
            for (var n : Support.NODES) {
                reports.put(n.key(), "/api/jobs/" + j.id + "/reports/" + n.key());
            }
            result.put("reports", reports);
            var pdfReports = Support.map("all", "/api/jobs/"+j.id+"/pdf/all");
            for(var node:Support.NODES)pdfReports.put(node.key(),"/api/jobs/"+j.id+"/pdf/"+node.key());
            result.put("pdf_reports",pdfReports);
            result.put("redline_review", RedlineReview.fromArtifacts(j.artifacts, j.r.mode()));
        }
        return result;
    }

    /** 发送 HTTP 响应（UTF-8 文本，防缓存，防嗅探） */
    static void send(HttpExchange exchange, int code, String body, String contentType) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType + "; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(code, bytes.length);
        var os = exchange.getResponseBody();
        try {
            os.write(bytes);
        } finally {
            if (os != null) os.close();
        }
    }

    /** 发送 JSON 响应 */
    static void jsonResponse(HttpExchange exchange, int code, Object data) throws IOException {
        send(exchange, code, Support.json(data), "application/json");
    }

    /** HTTP 请求分发路由：
     *  POST /api/jobs -> 创建调查
     *  GET / -> index.html
     *  GET /app.js /app.css -> 静态资源
     *  GET /api/jobs/{id} -> 任务状态
     *  GET /api/jobs/{id}/audit -> 审计记录
     *  GET /api/jobs/{id}/events -> SSE 事件流
     *  GET /api/jobs/{id}/reports/{key} -> Markdown/HTML 报告 */
    void handle(HttpExchange exchange) throws IOException {
        var path = exchange.getRequestURI().getPath();

        try {
            if ("POST".equals(exchange.getRequestMethod())) {
                var action = Pattern.compile("/api/jobs/([0-9a-f]{32})/(resume|cancel)").matcher(path);
                if (action.matches()) {
                    var job=jobs.get(action.group(1));
                    if (job==null) { jsonResponse(exchange,404,map("error","调查不存在")); return; }
                    if (!"application/json".equals(Objects.toString(exchange.getRequestHeaders().getFirst("Content-Type"),"").split(";")[0].strip())) {
                        jsonResponse(exchange,415,map("error","请使用 JSON")); return;
                    }
                    try {
                        var bytes=exchange.getRequestBody().readNBytes(1025);
                        if (bytes.length>1024) throw new IllegalArgumentException();
                        var body=Support.parse(new String(bytes,StandardCharsets.UTF_8));
                        if (!(body instanceof Map<?,?> values) || !Set.of("agent","step").containsAll(values.keySet()))
                            throw new IllegalArgumentException();
                        baseUrl(exchange);
                        if (action.group(2).equals("cancel")) {
                            cancel(job);
                            jsonResponse(exchange,202,map("id",job.id));
                        } else {
                            var submission=resume(job,Support.str(values.get("agent")),Support.str(values.get("step")));
                            jsonResponse(exchange,202,submissionResponse(exchange,submission));
                        }
                    } catch (IllegalStateException busy) { jsonResponse(exchange,409,map("error",busy.getMessage())); }
                    catch (RuntimeException invalid) { jsonResponse(exchange,400,map("error","请核对任务、智能体和步骤")); }
                    return;
                }
                // 项目资料库：任务创建时登记展示字段（此时报告尚未产出）。
                if ("/api/library/fields".equals(path)) {
                    String type = Objects.toString(exchange.getRequestHeaders().getFirst("Content-Type"), "").split(";")[0].strip();
                    if (!"application/json".equals(type)) { jsonResponse(exchange,415,map("error","请使用 JSON 提交资料库字段。")); return; }
                    byte[] raw = exchange.getRequestBody().readNBytes(16385);
                    if (raw.length == 0 || raw.length > 16384) { jsonResponse(exchange,raw.length==0?400:413,map("error","资料库字段为空或超过16KB限制。")); return; }
                    try {
                        var payload = Support.obj(Support.parse(new String(raw,StandardCharsets.UTF_8)));
                        String jobId = Support.str(payload.get("job_id"));
                        if (!jobs.containsKey(jobId)) { jsonResponse(exchange,404,map("error","调查不存在，无法登记资料库字段。")); return; }
                        libraryStore.recordFields(jobId, LibraryStore.parseFields(payload.get("fields")));
                        jsonResponse(exchange,200,map("ok",true,"job_id",jobId));
                    } catch (IllegalArgumentException bad) { jsonResponse(exchange,400,map("error",bad.getMessage())); }
                    return;
                }
                var qaRoute = Pattern.compile("/api/jobs/([0-9a-f]{32})/qa").matcher(path);
                if (qaRoute.matches()) {
                    var job = jobs.get(qaRoute.group(1));
                    if (job == null) { jsonResponse(exchange,404,map("error","调查不存在，请重新打开当前调查。")); return; }
                    String type = Objects.toString(exchange.getRequestHeaders().getFirst("Content-Type"), "").split(";")[0].strip();
                    if (!type.equals("application/json")) { jsonResponse(exchange,415,map("error","请使用 JSON 提交问题。")); return; }
                    byte[] body = exchange.getRequestBody().readNBytes(65537);
                    if (body.length > 65536) { jsonResponse(exchange,413,map("error","问题及上下文过长。")); return; }
                    InvestigationQa.Question question;
                    try { question = InvestigationQa.Question.parse(Support.parse(new String(body,StandardCharsets.UTF_8))); }
                    catch (Exception invalid) { jsonResponse(exchange,400,map("error","问题格式无效，问题须为1—2000字，上下文最多6条。")); return; }
                    if (!qaSlots.tryAcquire()) { jsonResponse(exchange,429,map("error","问答请求较多，请稍后重试。")); return; }
                    try { jsonResponse(exchange,200,job.qa.answer(question,job.status,job.artifacts,env)); }
                    catch (IllegalStateException busy) { jsonResponse(exchange,409,map("error",busy.getMessage())); }
                    finally { qaSlots.release(); }
                    return;
                }
                if (!"/api/jobs".equals(path)) {
                    jsonResponse(exchange, 404, map("error", "接口不存在。"));
                    return;
                }
                var ct = Objects.toString(
                    exchange.getRequestHeaders().getFirst("Content-Type"), ""
                ).split(";")[0].strip();
                if (!"application/json".equals(ct)) {
                    jsonResponse(exchange, 415, map("error", "请使用 JSON 提交调查参数。"));
                    return;
                }
                InputStream is = exchange.getRequestBody();
                var raw = is.readNBytes(16385);
                if (raw.length == 0 || raw.length > 16384) {
                    jsonResponse(exchange,raw.length==0?400:413,map("error","调查参数为空或超过16KB限制。"));return;
                }
                Request r;String requestId;
                try {
                    var body=Support.parse(new String(raw, StandardCharsets.UTF_8));
                    if(!(body instanceof Map<?,?>))throw new IllegalArgumentException();
                    var params=new java.util.LinkedHashMap<>(Support.obj(body));
                    Object businessId=params.remove("request_id");
                    String headerId=exchange.getRequestHeaders().getFirst("Idempotency-Key");
                    if(businessId!=null&&!(businessId instanceof String))throw new IllegalArgumentException();
                    requestId=businessId==null?(headerId==null?"":headerId):((String)businessId);
                    if(headerId!=null&&!headerId.equals(requestId))throw new IllegalArgumentException();
                    if(!requestId.isEmpty()&&!requestId.matches("[A-Za-z0-9_.:-]{1,128}"))throw new IllegalArgumentException();
                    params.putIfAbsent("mode","agentscope");
                    r = Request.validate(params);
                } catch (Exception e) {
                    jsonResponse(exchange, 400,
                        map("error", "参数无效，请检查企业 ID、四位报告年度、调查场景、操作人、interface_params 的字段及类型，以及 request_id（1—128位字母、数字、_.:-）。"));
                    return;
                }
                try {
                    baseUrl(exchange); // Validate URL configuration before creating an investigation.
                    var submission = submit(r,requestId);
                    var response=submissionResponse(exchange,submission);
                    exchange.getResponseHeaders().set("Location",(String)response.get("status_url"));
                    jsonResponse(exchange, submission.reused()?200:202, response);
                } catch (IllegalStateException | IllegalArgumentException e) {
                    jsonResponse(exchange, 409, map("error", e.getMessage()));
                }
                return;
            }

            if (!"GET".equals(exchange.getRequestMethod())) {
                jsonResponse(exchange, 405, map("error", "请求方法不支持"));
                return;
            }

            if ("/api/library".equals(path)) {
                jsonResponse(exchange, 200, libraryStore.snapshot());
                return;
            }

            var workbench = Pattern.compile("/workbench/([0-9a-f]{32})").matcher(path);
            if(workbench.matches()) {
                // Keep the requested identity in the page even if unavailable; never fall back to another job.
                String page=Support.resource("index.html").replace("<body>","<body class=\"task-workbench\" data-job-id=\""+workbench.group(1)+"\" data-loading-investigation=\"true\">");
                send(exchange,200,page,"text/html");return;
            }

            if (Set.of("/", "/app.js", "/app.css", "/qa.js").contains(path)) {
                var name = "/".equals(path) ? "index.html" : path.substring(1);
                var contentType = name.endsWith("js") ? "text/javascript"
                    : name.endsWith("css") ? "text/css"
                    : "text/html";
                send(exchange, 200, Support.resource(name), contentType);
                return;
            }

            var pattern = Pattern.compile("/api/jobs/([0-9a-f]{32})(?:/(audit|events|reports/[a-z_]+|pdf/[a-z_]+|qa/context|qa/sources/[0-9a-f]{24}))?");
            var m = pattern.matcher(path);
            if (m.matches()) {
                var j = jobs.get(m.group(1));
                if (j != null) {
                    var sub = m.group(2);
                    if (sub == null) {
                        jsonResponse(exchange, 200, snapshot(j));
                        return;
                    }
                    if(sub.startsWith("pdf/")) {
                        if(!"succeeded".equals(j.status)){jsonResponse(exchange,409,map("error","调查报告尚未成功生成，暂不能下载 PDF。"));return;}
                        String key=sub.substring(4);
                        if(!key.equals("all")&&Support.NODES.stream().noneMatch(n->n.key().equals(key))){jsonResponse(exchange,404,map("error","报告不存在。"));return;}
                        if(!pdfSlots.tryAcquire()){jsonResponse(exchange,429,map("error","PDF 正在导出，请稍后重试。"));return;}
                        try {
                            var reports=new java.util.LinkedHashMap<String,String>();
                            for(var node:Support.NODES)if(j.artifacts.containsKey(node.key()) && (key.equals("all")||node.key().equals(key)))reports.put(node.key(),Files.readString(j.artifacts.get(node.key())));
                            byte[] pdf=PdfReports.render(j.r,reports);
                            String label=key.equals("all")?"合并尽调报告":Support.NODES.stream().filter(n->n.key().equals(key)).findFirst().orElseThrow().label();
                            String filename=java.net.URLEncoder.encode(j.r.name()+"-"+label+".pdf",StandardCharsets.UTF_8).replace("+","%20");
                            exchange.getResponseHeaders().set("Content-Type","application/pdf");
                            exchange.getResponseHeaders().set("Content-Disposition","attachment; filename=\"report-"+key+".pdf\"; filename*=UTF-8''"+filename);
                            exchange.getResponseHeaders().set("Cache-Control","no-store");exchange.getResponseHeaders().set("X-Content-Type-Options","nosniff");
                            exchange.sendResponseHeaders(200,pdf.length);try(var output=exchange.getResponseBody()){output.write(pdf);}
                        }finally{pdfSlots.release();}
                        return;
                    }
                    if ("audit".equals(sub)) {
                        jsonResponse(exchange, 200, map(
                            "task_id", j.id,
                            "records", j.trail.after(0).stream()
                                .map(e -> e.get("audit"))
                                .toList()
                        ));
                        return;
                    }
                    if ("events".equals(sub)) {
                        if ("history=1".equals(exchange.getRequestURI().getRawQuery())) {
                            var events = j.trail.after(0);
                            int cursor = events.isEmpty() ? 0 : ((Number) events.get(events.size()-1).get("id")).intValue();
                            jsonResponse(exchange, 200, map("events", events.stream().filter(Main::enabledEvent).toList(), "cursor", cursor));
                            return;
                        }
                        stream(exchange, j);
                        return;
                    }
                    if ("qa/context".equals(sub)) {
                        jsonResponse(exchange,200,j.qa.context(j.status,j.artifacts)); return;
                    }
                    if (sub.startsWith("qa/sources/")) {
                        var source = j.qa.source(sub.substring(11),j.status,j.artifacts);
                        if (source != null) { send(exchange,200,source.label()+"\n\n"+source.text(),"text/plain"); return; }
                        jsonResponse(exchange,404,map("error","当前调查中没有此出处。")); return;
                    }
                    var name = sub.substring(8);
                    boolean draft=Set.of("partial","limited").contains(j.status);
                    if (("succeeded".equals(j.status)||draft) && ((!draft && name.equals("html"))||Support.NODES.stream().anyMatch(n->n.key().equals(name))) && j.artifacts.containsKey(name)) {
                        var content = Files.readString(j.artifacts.get(name));
                        if(draft) content="【未正式交付，仅供人工复核】\n\n"+content;
                        if(name.equals("html"))content=Reports.compactInvestigationView(currentReportView(j,content));
                        send(exchange, 200, content,
                            "html".equals(name) ? "text/html" : "text/plain");
                        return;
                    }
                }
            }

            jsonResponse(exchange, 404,
                map("error", "任务或文件不存在，请核对工作台地址及服务使用的调查输出目录。"));
        } catch (IOException e) {
            exchange.close();
        } catch (Exception e) {
            jsonResponse(exchange, 500, map("error", "服务处理失败，请查看终端。"));
        }
    }

    /** Project archived workbenches onto the enabled registry without rewriting archived files. */
    static boolean enabledEvent(Map<String,Object> event) {
        String agent=Support.str(event.get("agent"));
        return agent.equals("system")||Support.NODES.stream().anyMatch(n->n.key().equals(agent));
    }
    static String currentReportView(Job job,String archived) throws IOException {
        long tabs=Pattern.compile("data-panel=\"[^\"]+\"").matcher(archived).results().count();
        if (tabs == Support.NODES.size()) {
            if (archived.contains("<div data-dealer-editor>")) return archived;
            // 旧版九技能报告直接复用已归档的 HTML，避免重新渲染其他报告。
            int index = Support.NODES.stream().map(Support.Node::key).toList().indexOf("due_diligence");
            int panel = archived.indexOf("<section id=\"section-" + index + "\"");
            if (index < 0 || panel < 0) return archived;
            int from = archived.indexOf('>', panel) + 1;
            int to = archived.indexOf("</section>", from);
            if (from == 0 || to < from) return archived;
            return archived.substring(0, from) + Reports.editableDueReport(archived.substring(from, to)) + archived.substring(to);
        }
        var reports=new java.util.LinkedHashMap<String,String>();
        for(var node:Support.NODES)reports.put(node.key(),job.artifacts.containsKey(node.key()) ? Files.readString(job.artifacts.get(node.key())) : "# "+node.label()+"\n\n本历史调查未执行此新增技能，无可用报告。");
        var timestamp=Pattern.compile("<time datetime=\"([^\"]+)\"").matcher(archived);
        String generatedAt=timestamp.find()?timestamp.group(1):job.finished==null?job.started:job.finished;
        return Reports.render(reports,job.r,generatedAt);
    }

    void stream(HttpExchange exchange, Job j) throws IOException {
        var afterStr = exchange.getRequestHeaders().getFirst("Last-Event-ID");
        if (afterStr == null || afterStr.isEmpty()) {
            afterStr = "0";
            var q = exchange.getRequestURI().getRawQuery();
            if (q != null) {
                for (var pair : q.split("&")) {
                    if (pair.startsWith("after=")) {
                        afterStr = URLDecoder.decode(pair.substring(6), StandardCharsets.UTF_8);
                    }
                }
            }
        }
        int after;
        try {
            after = Integer.parseInt(afterStr);
            if (after < 0) throw new NumberFormatException();
        } catch (Exception e) {
            jsonResponse(exchange, 400, map("error", "事件序号无效"));
            return;
        }

        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(200, 0);
        var os = exchange.getResponseBody();
        try {
            while (true) {
                var events = j.trail.after(after);
                var terminal = TERMINAL.contains(j.status);
                for (var e : events) {
                    after = ((Number)e.get("id")).intValue();
                    if(!enabledEvent(e))continue;
                    var line = "id: " + e.get("id") + "\ndata: " + Support.json(e) + "\n\n";
                    os.write(line.getBytes(StandardCharsets.UTF_8));
                    after = ((Number) e.get("id")).intValue();
                }
                os.write(": heartbeat\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
                if (terminal) break;
                if (events.isEmpty()) {
                    synchronized (j.trail) {
                        try {
                            j.trail.wait(5000);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            throw t;
        } finally {
            if (os != null) os.close();
        }
    }

    public static void main(String[] args) throws Exception {
        var params = new HashMap<String, String>();
        var cli = false;
        for (var i = 0; i < args.length; i++) {
            if ("--cli".equals(args[i])) {
                cli = true;
            } else if (args[i].startsWith("--")) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("参数格式：--名称 值");
                }
                params.put(args[i].substring(2), args[++i]);
            }
        }

        if (params.containsKey("validate")) {
            var type = params.get("validate");
            var input = Objects.requireNonNull(params.get("input"), "校验需要 --input 文件路径");
            var inputPath = Path.of(input);
            var content = Files.readString(inputPath);
            var data = Set.of("financial", "industry", "equity", "due_diligence").contains(type)
                ? content
                : Support.parse(content);
            var result = Validators.validate(type, data);
            System.out.println(Support.json(result));
            if (!Boolean.TRUE.equals(result.get("passed"))) {
                System.exit(1);
            }
            return;
        }

        if (params.containsKey("render")) {
            var mdPath = Path.of(params.get("render")).toAbsolutePath().normalize();
            var baseName = mdPath.getFileName().toString().replaceFirst("\\.[^.]+$", "");
            var name = baseName + ".html";
            var htmlPath = Path.of(params.getOrDefault("output",
                mdPath.resolveSibling(name).toString())).toAbsolutePath().normalize();
            if (mdPath.equals(htmlPath)) {
                throw new IllegalArgumentException("HTML输出路径不能与Markdown源文件相同");
            }
            Support.write(htmlPath, Reports.renderSingle(Files.readString(mdPath)));
            System.out.println("HTML report: " + htmlPath);
            return;
        }

        var runsDir = Path.of(params.getOrDefault("runs-dir", "runs")).toAbsolutePath();
        var env = AgentScopeAgent.environment(Path.of(params.getOrDefault("env-file", ".env")));

        if (cli) {
            var req = Request.validate(map(
                "company_id", params.getOrDefault("company-id", ""),
                "company_name", params.getOrDefault("company-name", ""),
                "report_period", params.getOrDefault("report-period", ""),
                "scenario", params.getOrDefault("scenario", "贷前尽调"),
                "operator", params.getOrDefault("operator", "DEMO_OPERATOR"),
                "mode", params.getOrDefault("mode", "agentscope"),
                "user_materials", params.getOrDefault("user-materials", "")
            ));
            var trail = new AuditTrail(runsDir.resolve(
                UUID.randomUUID().toString().replace("-", "")), req);
            try {
                var artifacts = Analysis.run(req, trail, env);
                trail.emit("system","job",trail.outcome,"succeeded".equals(trail.outcome)?"调查完成":"调查结果须人工复核");
                artifacts.forEach((k, v) -> {
                    System.out.println(k + ": " + v);
                });
            } catch (Exception e) {
                trail.emit("system", "job", "failed", "调查失败，请查看当前任务诊断记录");
                throw e;
            }
            return;
        }

        var app = new Main(runsDir, env);
        var executor = Executors.newCachedThreadPool();
        String host=params.getOrDefault("host",env.getOrDefault("SERVER_HOST","127.0.0.1"));
        var server = HttpServer.create(new InetSocketAddress(host,
            Integer.parseInt(params.getOrDefault("port", "8000"))), 0);
        server.setExecutor(executor);
        server.createContext("/", Objects.requireNonNull(app::handle));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            app.runner.shutdown();
            while (true) {
                try {
                    if (app.runner.awaitTermination(30, TimeUnit.SECONDS)) break;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            executor.shutdownNow();
        }));
        server.start();
        System.out.println("Server running on http://"+(host.contains(":")?"["+host+"]":host)+":" + server.getAddress().getPort());
    }

    final static class Job {
        final String id;
        final Request r;
        final AuditTrail trail;
        final InvestigationQa qa;
        final String started;
        final String requestId;
        volatile String status;
        String parentId="",providerMode="";
        volatile boolean stop;
        Thread worker;
        volatile String finished;
        volatile String error;
        volatile Map<String, Path> artifacts;

        Job(Request r, Path root) {
            this(UUID.randomUUID().toString().replace("-", ""),r,root,Support.now(),"");
        }
        Job(String id, Request r, Path root, String started, String requestId) {
            this.started=started;this.requestId=requestId;this.status="queued";this.id=id;this.r=r;
            this.trail = new AuditTrail(root.resolve(id), r);
            this.qa = new InvestigationQa(id, r, trail);
        }
    }
}
