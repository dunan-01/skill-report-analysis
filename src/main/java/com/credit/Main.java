package com.credit;
import com.credit.support.Support;
import com.credit.agent.AgentScopeAgent;
import com.credit.job.Job;
import com.credit.job.JobStore;
import com.credit.job.JobService;
import com.credit.web.Cli;
import com.credit.web.RouteTable;
import com.credit.web.WebRoutes;
import com.credit.web.WebContext;
import com.credit.web.HttpResponses;
import com.credit.web.ReportViews;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** HTTP 入口。启动 JDK 内置 HttpServer，按显式路由表分发请求；任务生命周期由 JobService 承担。
 *  本类保留外部/测试使用的门面方法，避免结构拆分改变调用方。 */
public final class Main {

    /** 任务池，key=jobId（32 位 hex）。兼容门面，实际由 JobService 持有。 */
    final Map<String, Job> jobs;
    /** 后台调查执行器。兼容门面，实际由 JobService 持有。 */
    final ExecutorService runner;
    final JobStore jobStore;
    final int jobConcurrency;
    final int jobTimeoutSeconds;
    final Path root;

    private final JobService service;
    private final RouteTable routes;

    Main(Path root, Map<String, String> env) {
        this.service = new JobService(root, env);
        this.jobs = service.jobs;
        this.runner = service.runner;
        this.jobStore = service.jobStore;
        this.jobConcurrency = service.concurrency;
        this.jobTimeoutSeconds = service.jobTimeoutSeconds;
        this.root = service.root;
        this.routes = WebRoutes.build(new WebContext(service));
    }

    static final Set<String> TERMINAL = JobService.TERMINAL;

    synchronized JobService.Submission resume(Job source, String agent, String step) {
        return service.resume(source, agent, step);
    }

    synchronized void cancel(Job job) {
        service.cancel(job);
    }

    synchronized Job create(Support.Request r) {
        return service.submit(r, "").job();
    }

    synchronized JobService.Submission submit(Support.Request r, String requestId) {
        return service.submit(r, requestId);
    }

    static String validatePublicBaseUrl(String value) {
        return JobService.validatePublicBaseUrl(value);
    }

    Map<String, Object> snapshot(Job j) {
        return service.snapshot(j);
    }

    /** 按显式路由表分发；未注册路径返回 404，未知方法返回 405。 */
    void handle(HttpExchange exchange) throws IOException {
        try {
            if (routes.dispatch(exchange)) return;
            String path = exchange.getRequestURI().getPath();
            if (!"GET".equals(exchange.getRequestMethod())
                    && !"POST".equals(exchange.getRequestMethod())
                    && routes.hasPath(path)) {
                HttpResponses.methodNotAllowed(exchange);
                return;
            }
            HttpResponses.notFound(exchange);
        } catch (IOException e) {
            exchange.close();
        } catch (Exception e) {
            HttpResponses.internalError(exchange);
        }
    }

    static boolean enabledEvent(Map<String, Object> event) {
        return ReportViews.enabledEvent(event);
    }

    static String currentReportView(Job job, String archived) throws IOException {
        return ReportViews.currentReportView(job, archived);
    }

    void shutdown() {
        service.shutdown();
    }

    public static void main(String[] args) throws Exception {
        var params = Cli.parse(args);
        if (params == null) return; // 一次性命令已处理。

        var runsDir = Path.of(params.getOrDefault("runs-dir", "runs")).toAbsolutePath();
        var env = AgentScopeAgent.environment(Path.of(params.getOrDefault("env-file", ".env")));
        var app = new Main(runsDir, env);
        var executor = Executors.newCachedThreadPool();
        String host = params.getOrDefault("host", env.getOrDefault("SERVER_HOST", "127.0.0.1"));
        var server = HttpServer.create(new InetSocketAddress(host,
            Integer.parseInt(params.getOrDefault("port", "8000"))), 0);
        server.setExecutor(executor);
        server.createContext("/", Objects.requireNonNull(app::handle));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            app.shutdown();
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
        System.out.println("Server running on http://"
                + (host.contains(":") ? "[" + host + "]" : host) + ":" + server.getAddress().getPort());
    }
}
