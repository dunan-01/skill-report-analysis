package com.credit.job;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.support.ModelRuntime;
import com.credit.data.DataProvider;
import com.credit.guard.ConfigCheck;
import com.credit.agent.Skills;
import com.credit.pipeline.Analysis;
import com.credit.pipeline.SingleAgentRun;
import com.credit.report.RedlineReview;
import com.credit.library.LibraryStore;
import com.sun.net.httpserver.HttpExchange;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

/** 调查任务的生命周期服务：接收、排队、执行、取消、续跑与状态投影。
 *  从 Main 中拆出，HTTP 路由只负责参数解析和响应，不再直接操作任务执行细节。 */
public final class JobService {

    public static final Set<String> TERMINAL = Set.of("succeeded", "failed", "partial", "limited", "cancelled");

    public final Map<String, Job> jobs;
    public final ExecutorService runner;
    public final JobRunner jobRunner;
    public final int concurrency;
    public final int jobTimeoutSeconds;
    public final JobStore jobStore;
    public final LibraryStore libraryStore;
    public final RunRetention retention;
    public final Path root;
    public final Map<String, String> env;
    public final String publicBaseUrl;
    private final Map<String,Object> workflow;

    public JobService(Path root, Map<String, String> env) {
        this.jobs = new ConcurrentHashMap<>();
        this.root = root;
        this.env = Map.copyOf(env);
        var model = new ModelRuntime(env);
        this.concurrency = Math.min(setting(env, "JOB_CONCURRENCY", 2, 32), model.maxConcurrency);
        this.jobTimeoutSeconds = setting(env, "JOB_TIMEOUT_SECONDS", 7200, 86400);
        this.jobRunner = new JobRunner(this.concurrency, this.jobTimeoutSeconds);
        this.runner = jobRunner.runner;
        var provider = DataProvider.configured(env); // 启动即校验接口配置，不发起网络请求。
        ConfigCheck.validate(env);    // 校验技能/工具/接口/规则之间的交叉引用，配置漂移立即失败。
        this.workflow = Skills.workflows(provider);
        this.publicBaseUrl = validatePublicBaseUrl(env.getOrDefault("PUBLIC_BASE_URL", ""));
        this.jobStore = new JobStore(root);
        this.libraryStore = new LibraryStore(root);
        this.retention = new RunRetention(root, env);
        for (var job : jobStore.load()) jobs.put(job.id, job);
    }

    private static int setting(Map<String, String> env, String key, int fallback, int max) {
        try {
            int n = Integer.parseInt(env.getOrDefault(key, "" + fallback).strip());
            if (n >= 1 && n <= max) return n;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException(key + " 须为 1 至 " + max + " 的整数");
    }

    public record Submission(Job job, boolean reused) {}

    public synchronized Job create(Support.Request r) {
        return submit(r, "").job();
    }

    /** 同一个 request_id 的重复提交直接返回原任务，不重复执行。 */
    public synchronized Submission submit(Support.Request r, String requestId) {
        r.requireAgentScope();
        if (!requestId.isEmpty()) {
            var existing = jobs.values().stream().filter(j -> requestId.equals(j.requestId)).findFirst().orElse(null);
            if (existing != null) {
                if (!existing.r.equals(r))
                    throw new IllegalArgumentException("request_id 已用于其他调查参数，请使用新的 request_id。");
                return new Submission(existing, true);
            }
        }
        return start(r, requestId, null, "", "");
    }

    public synchronized Submission resume(Job source, String agent, String step) {
        if (!TERMINAL.contains(source.status) || !"agentscope".equals(source.r.mode()))
            throw new IllegalStateException("当前任务不能续跑");
        if (!source.providerMode.isEmpty()
                && !source.providerMode.equals(env.getOrDefault("DATA_PROVIDER_MODE", "mock").strip()))
            throw new IllegalStateException("数据模式已切换，请重新录入调查");
        if (!agent.isBlank()) {
            var node = Support.node(agent);
            if (!step.isEmpty()
                    && (!Skills.onDemand(agent)
                        || Skills.steps(node).stream().noneMatch(t -> t.id().equals(step))))
                throw new IllegalArgumentException("该智能体不支持指定的步骤");
        } else if (!step.isEmpty()) throw new IllegalArgumentException("请指定智能体");
        return start(source.r, "", source, agent, step);
    }

    public synchronized void cancel(Job job) {
        if (TERMINAL.contains(job.status)) return;
        jobRunner.cancel(job);
    }

    private Submission start(Support.Request r, String requestId, Job source, String agent, String step) {
        if ("real".equals(env.getOrDefault("DATA_PROVIDER_MODE", "mock").strip()) && r.companyName().isBlank())
            throw new IllegalArgumentException("真实数据模式需要企业名称");
        long active = jobRunner.activeCount(jobs);
        if (active >= concurrency) {
            throw new IllegalStateException("已有 " + active + " 个调查进行中（并发上限 " + concurrency + "），请等待完成后再提交。");
        }
        var single = source != null && !agent.isBlank() && step.isEmpty()
                && Set.of("succeeded", "limited").contains(source.status)
                ? SingleAgentRun.capture(agent, source.trail, source.artifacts) : null;
        var j = new Job(UUID.randomUUID().toString().replace("-", ""), r, root, Support.now(), requestId);
        j.providerMode = env.getOrDefault("DATA_PROVIDER_MODE", "mock").strip();
        if (source != null) {
            j.parentId = source.id;
            j.trail.parent = source.trail.root;
            j.trail.retryAgent = agent;
            j.trail.retryStep = step;
            j.singleAgent = single == null ? "" : agent;
            j.trail.emit("system", "resume", "running", single == null ? "核对断点后续跑" : "仅重新调查所选智能体，其余报告沿用原稿", "source_job", source.id,
                    "retry_agent", agent, "retry_step", step);
            try { libraryStore.inheritFields(source.id, j.id); }
            catch (Exception libraryError) { System.err.println("[" + j.id + "] 资料库展示字段继承失败。"); }
        }
        jobStore.save(j);
        jobs.put(j.id, j);
        jobRunner.execute(j, () -> runJob(j, r, single));
        return new Submission(j, false);
    }

    private void runJob(Job j, Support.Request r, SingleAgentRun single) {
        String status = "failed";
        try {
            synchronized (this) {
                j.worker = Thread.currentThread();
                if (j.stop || j.timedOut) throw new InterruptedException();
                j.status = "running";
            }
            jobStore.save(j);
            j.artifacts = Analysis.run(r, j.trail, env, single);
            status = j.trail.outcome;
        } catch (Exception e) {
            if (!j.stop && !j.timedOut)
                System.err.println("[" + j.id + "] " + Support.redact(Support.str(e.getMessage())));
        } finally {
            jobRunner.clearTimeout(j.id);
            boolean timedOut;
            synchronized (this) {
                j.worker = null;
                timedOut = j.timedOut && !j.stop;
                if (j.stop) { status = "cancelled"; Thread.interrupted(); }
                else if (timedOut) { status = "failed"; Thread.interrupted(); }
                j.finished = Support.now();
                j.error = timedOut
                        ? "调查超过 " + jobTimeoutSeconds + " 秒，已停止并保留断点，可重新调查。"
                        : switch (status) {
                            case "failed" -> "调查未完成，请检查服务终端及任务审计记录。";
                            case "cancelled" -> "调查已停止，可从已保存的断点继续。";
                            case "limited" -> "报告包含受限结论，须人工复核。";
                            case "partial" -> "部分分支未交付，已有报告仅供复核。";
                            default -> null;
                        };
                j.status = status;
            }
            if ("succeeded".equals(status)) {
                try { libraryStore.archiveJob(j); }
                catch (Exception libraryError) {
                    System.err.println("[" + j.id + "] 资料库归档失败，请检查调查输出目录写权限。");
                }
            }
            if (j.stop || timedOut) {
                j.artifacts = Map.of();
                try {
                    Support.write(j.trail.root.resolve("summary.json"), Support.json(map("run_id", j.id,
                            "status", status, "finished_at", j.finished, "model_usage", j.trail.runtime.snapshot())));
                } catch (java.io.UncheckedIOException failure) {
                    System.err.println("[" + j.id + "] 摘要写入失败");
                }
            }
            try {
                j.trail.emit("system", "job", status, j.error == null ? "调查完成" : j.error);
                jobStore.save(j);
            } catch (Exception persistence) {
                System.err.println("[" + j.id + "] 任务状态保存失败，请检查调查目录写权限。");
            }
            try { retention.apply(jobs); }
            catch (Exception cleanup) { System.err.println("[runs] 归档清理失败，请检查输出目录写权限。"); }
            synchronized (j.trail) { j.trail.notifyAll(); }
        }
    }

    public void shutdown() {
        jobRunner.shutdown();
    }

    private static Map<String, Object> map(Object... entries) {
        return Support.map(entries);
    }

    public static String validatePublicBaseUrl(String value) {
        value = value.strip().replaceAll("/+$", "");
        if (value.isEmpty()) return "";
        var uri = URI.create(value);
        if (!Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(uri.getPath() == null || uri.getPath().isEmpty()))
            throw new IllegalArgumentException(
                    "PUBLIC_BASE_URL 须为浏览器可访问的 http/https 服务根地址，不含路径、凭证或查询参数。");
        return value;
    }

    public String baseUrl(HttpExchange exchange) {
        if (!publicBaseUrl.isEmpty()) return publicBaseUrl;
        String host = exchange.getRequestHeaders().getFirst("Host");
        return validatePublicBaseUrl("http://"
                + (host == null
                    ? exchange.getLocalAddress().getHostString() + ":" + exchange.getLocalAddress().getPort()
                    : host));
    }

    public Map<String, Object> submissionResponse(HttpExchange exchange, Submission submission) {
        var j = submission.job();
        String base = baseUrl(exchange), api = base + "/api/jobs/" + j.id;
        return Support.map("id", j.id, "job_id", j.id, "request_id", j.requestId, "status", j.status,
                "reused", submission.reused(), "workbench_url", base + "/workbench/" + j.id,
                "status_url", api, "events_url", api + "/events");
    }

    /** 构建任务状态快照（含 workflow、节点列表、报告 URL）。 */
    public Map<String, Object> snapshot(Job j) {
        var result = (Map<String, Object>) Support.map(
            "id", j.id,
            "status", j.status,
            "parent_id", j.parentId, "single_agent", j.singleAgent,
            "can_resume", TERMINAL.contains(j.status) && "agentscope".equals(j.r.mode()),
            "can_cancel", !TERMINAL.contains(j.status) && !j.stop,
            "mode", j.r.mode(),
            "request_id", j.requestId,
            "workbench_url", "/workbench/" + j.id,
            "summary", j.r.context(),
            "started_at", j.started,
            "workflow", workflow,
            "nodes", Support.NODES.stream().map(n -> Support.map(
                "key", n.key(),
                "label", n.label(),
                "upstream", n.upstream(),
                "analysis_label", Skills.analysisLabel(n.key()),
                "focus", Skills.focus(n.key()),
                "restart_steps", Skills.onDemand(n.key()) && TERMINAL.contains(j.status)
                        ? Skills.steps(n).stream().collect(java.util.stream.Collectors.toMap(Skills.Step::id,
                            Skills.Step::label, (a, b) -> a, java.util.LinkedHashMap::new)) : Support.map(),
                "phase_checks", Skills.phaseChecks(n),
                "step_details", Skills.stepDetails(n)
            )).toList(),
            "audit_url", "/api/jobs/" + j.id + "/audit",
            "event_count", j.trail.after(0).size()
        );
        // 运行中即可查看已完成智能体的报告；与正式 reports 分开，避免把半成品当作已交付。
        var liveReports = Support.map();
        for (var n : Support.NODES)
            if (j.trail.liveReport(n.key()) != null)
                liveReports.put(n.key(), "/api/jobs/" + j.id + "/reports/" + n.key());
        result.put("live_reports", liveReports);
        if (j.finished != null) result.put("finished_at", j.finished);
        if (j.error != null) result.put("error", j.error);
        if (Set.of("partial", "limited").contains(j.status)) {
            var drafts = Support.map();
            for (var n : Support.NODES) if (j.artifacts.containsKey(n.key()))
                drafts.put(n.key(), "/api/jobs/" + j.id + "/reports/" + n.key());
            result.put("drafts", drafts);
            result.put("requires_manual_review", true);
        }
        // 历史 limited 任务（受限不再作为终态）同样按已完成交付报告与红线复核结果。
        if (Set.of("succeeded", "limited").contains(j.status)) {
            // Only expose delivery flags, never local paths, raw drafts or rejected claims.
            var file=j.artifacts.get("summary");
            if (file!=null && Files.isRegularFile(file)) {
                try {
                    var summary=Support.obj(Support.parse(Files.readString(file)));
                    var view=Support.obj(result.get("summary"));
                    var agents=Support.map();
                    Support.obj(summary.get("agents")).forEach((key,raw) -> {
                        var meta=Support.obj(raw);
                        agents.put(key,Support.map("status",meta.get("status"),"review_steps",Support.arr(meta.get("review_steps"))));
                    });
                    view.put("agents",agents);
                    view.put("limited_agents",Support.arr(summary.get("limited_agents")));
                    view.put("requires_manual_review",Boolean.TRUE.equals(summary.get("requires_manual_review")));
                } catch (java.io.IOException | IllegalArgumentException missing) {
                    result.put("review_metadata_unavailable",true);
                }
            }
            var reports = (Map<String, Object>) Support.map();
            reports.put("html", "/api/jobs/" + j.id + "/reports/html");
            for (var n : Support.NODES)
                reports.put(n.key(), "/api/jobs/" + j.id + "/reports/" + n.key());
            result.put("reports", reports);
            var pdfReports = Support.map("all", "/api/jobs/" + j.id + "/pdf/all");
            for (var node : Support.NODES)
                pdfReports.put(node.key(), "/api/jobs/" + j.id + "/pdf/" + node.key());
            result.put("pdf_reports", pdfReports);
            result.put("redline_review", RedlineReview.fromArtifacts(j.artifacts, j.r.mode()));
        }
        return result;
    }

    public boolean isTerminal(Job j) {
        return TERMINAL.contains(j.status);
    }

    public Job find(String id) {
        if (!id.matches("[0-9a-f]{32}")) return null;
        return jobs.get(id);
    }
}
