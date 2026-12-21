package com.credit.agent;

import com.credit.support.AuditTrail;
import com.credit.support.ModelRuntime;
import com.credit.support.Support;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.model.transport.HttpTransportException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static com.credit.support.Support.*;

/** P0-6/P0-7：逐次 HTTP 审计、槽位等待、5xx 重试与 4xx 快速失败。 */
public class ModelAuditTest {
    static final Request REQUEST = new Request("demo-audit", "审计验证企业", "2025", "贷前尽调", "tester", "agentscope", map());

    static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    static String completion() {
        return json(map(
                "id", "chatcmpl-test",
                "object", "chat.completion",
                "created", 1,
                "model", "stub",
                "choices", List.of(map("index", 0,
                        "message", map("role", "assistant", "content", "ok"),
                        "finish_reason", "stop")),
                "usage", map("prompt_tokens", 3, "completion_tokens", 2, "total_tokens", 5)));
    }

    static HttpServer server(List<Integer> statuses, AtomicInteger count) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            int n = count.incrementAndGet();
            int status = n <= statuses.size() ? statuses.get(n - 1) : 200;
            try {
                exchange.getRequestBody().readAllBytes();
                byte[] data = (status == 200 ? completion() : "bad gateway").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, data.length);
                exchange.getResponseBody().write(data);
            } finally {
                exchange.close();
            }
        });
        server.start();
        return server;
    }

    static Map<String, String> env(int port, String attempts) {
        return Map.of(
                "LLM_BASE_URL", "http://127.0.0.1:" + port + "/v1",
                "LLM_MODEL", "stub",
                "LLM_API_KEY", "stub",
                "LLM_MAX_ATTEMPTS", attempts,
                "LLM_RETRY_INITIAL_BACKOFF_SECONDS", "0",
                "LLM_RETRY_MAX_BACKOFF_SECONDS", "0",
                "LLM_RETRY_BACKOFF_MULTIPLIER", "1.0");
    }

    static List<Map<String, Object>> lines(Path file) throws IOException {
        var result = new ArrayList<Map<String, Object>>();
        for (String line : Files.readAllLines(file)) {
            if (!line.isBlank()) result.add(obj(parse(line)));
        }
        return result;
    }

    static void retryPolicy() {
        check(!RetryPolicy.retryable(new HttpTransportException("bad request", 400, "bad")), "400 no retry");
        check(!RetryPolicy.retryable(new HttpTransportException("unauthorized", 401, "bad")), "401 no retry");
        check(!RetryPolicy.retryable(new HttpTransportException("not found", 404, "bad")), "404 no retry");
        check(!RetryPolicy.retryable(new HttpTransportException("unprocessable", 422, "bad")), "422 no retry");
        for (int status : new int[]{408, 425, 429, 500, 502, 503, 504})
            check(RetryPolicy.retryable(new HttpTransportException("retryable", status, "bad")), "retry " + status);
        check(!RetryPolicy.retryable(new HttpTransportException("not implemented", 501, "bad")), "501 no retry");
        check(!RetryPolicy.retryable(new HttpTransportException("http version", 505, "bad")), "505 no retry");
        check(RetryPolicy.retryable(new IOException("connection reset")), "io retry");
        check(RetryPolicy.retryable(new TimeoutException("read timed out")), "timeout retry");
        check(!RetryPolicy.retryable(new InterruptedException("cancelled")), "interrupt no retry");
        check(!RetryPolicy.retryable(new CancellationException("cancelled")), "cancel no retry");
        check("http_502".equals(RetryPolicy.category(new HttpTransportException("bad gateway", 502, "bad"))), "502 category");
        check("timeout".equals(RetryPolicy.category(new TimeoutException())), "timeout category");
        check("cancelled".equals(RetryPolicy.category(new CancellationException())), "cancel category");
    }

    static void retryThenSuccess() throws Exception {
        var count = new AtomicInteger();
        var server = server(List.of(502, 502), count);
        try {
            var trail = new AuditTrail(Files.createTempDirectory("model-audit-"), REQUEST);
            trail.runtime = new ModelRuntime(Map.of("LLM_MAX_CONCURRENCY", "3", "LLM_TIMEOUT_SECONDS", "30"));
            var box = new Toolbox(node("industry"), REQUEST);
            var settings = AgentScopeAgent.settings(env(server.getAddress().getPort(), "3"));
            check(settings.maxAttempts() == 3 && settings.initialBackoffMs() == 0
                    && settings.backoffMultiplier() == 1.0d, "retry settings parsed");
            var agent = new AgentScopeAgent(settings, box, trail, "只返回 ok");
            check("ok".equals(agent.reply("hi")), "succeeds after retries");
            check(count.get() == 3, "two retries then success, got " + count.get());

            var http = lines(trail.root.resolve("diagnostics/industry/http-attempts.jsonl"));
            check(http.size() == 3, "three HTTP attempts recorded");
            check(Integer.valueOf(502).equals(http.get(0).get("status_code"))
                    && Integer.valueOf(502).equals(http.get(1).get("status_code"))
                    && Integer.valueOf(200).equals(http.get(2).get("status_code")), "status sequence");
            check(Boolean.TRUE.equals(http.get(0).get("retryable"))
                    && Boolean.TRUE.equals(http.get(1).get("retryable"))
                    && Boolean.FALSE.equals(http.get(2).get("retryable")), "retryable flags");
            check(http.get(0).get("started_at") != null && http.get(0).get("finished_at") != null
                    && ((Number) http.get(0).get("duration_ms")).longValue() >= 0, "timing fields");
            check("skill_step:0".equals(http.get(0).get("phase")) || "report".equals(http.get(0).get("phase")),
                    "phase captured: " + http.get(0).get("phase"));

            var calls = lines(trail.root.resolve("diagnostics/industry/model-calls.jsonl"));
            check(calls.size() == 1, "one Java-level model call");
            var call = calls.get(0);
            check(Boolean.TRUE.equals(call.get("success")) && ((Number) call.get("http_requests")).longValue() == 3
                    && ((Number) call.get("retries")).longValue() == 2, "call records retries");
            check(call.get("slot_wait_ms") != null && call.get("duration_ms") != null
                    && call.get("started_at") != null && call.get("finished_at") != null, "call timing fields");

            var usage = obj(obj(trail.runtime.snapshot()).get("industry"));
            check(((Number) usage.get("calls")).longValue() == 1
                    && ((Number) usage.get("http_requests")).longValue() == 3
                    && ((Number) usage.get("retries")).longValue() == 2
                    && ((Number) usage.get("http_calls")).longValue() == 3
                    && ((Number) usage.get("http_failures")).longValue() == 2, "runtime aggregates attempts");
            var byStatus = obj(usage.get("http_status"));
            check(((Number) byStatus.get("502")).longValue() == 2 && ((Number) byStatus.get("200")).longValue() == 1,
                    "status histogram");

            var events = trail.events.stream().filter(e -> str(e.get("step")).equals("model:http")).toList();
            check(events.size() == 3, "model:http events emitted");
            check(events.stream().anyMatch(e -> "failed".equals(e.get("status")) && Integer.valueOf(502).equals(e.get("status_code"))),
                    "failed http event has status code");
            check(trail.events.stream().anyMatch(e -> str(e.get("step")).equals("model:call")
                    && "succeeded".equals(e.get("status"))), "model:call succeeded event");
        } finally {
            server.stop(0);
        }
    }

    static void clientErrorNoRetry() throws Exception {
        var count = new AtomicInteger();
        var server = server(List.of(400), count);
        try {
            var trail = new AuditTrail(Files.createTempDirectory("model-audit-400-"), REQUEST);
            trail.runtime = new ModelRuntime(Map.of("LLM_MAX_CONCURRENCY", "3", "LLM_TIMEOUT_SECONDS", "30"));
            var box = new Toolbox(node("industry"), REQUEST);
            var settings = AgentScopeAgent.settings(env(server.getAddress().getPort(), "3"));
            var agent = new AgentScopeAgent(settings, box, trail, "只返回 ok");
            boolean failed = false;
            try {
                agent.reply("hi");
            } catch (IOException expected) {
                failed = true;
            }
            check(failed, "400 must fail");
            check(count.get() == 1, "400 must not retry, got " + count.get());
            var calls = lines(trail.root.resolve("diagnostics/industry/model-calls.jsonl"));
            check(calls.size() == 1 && Boolean.FALSE.equals(calls.get(0).get("success"))
                    && "http_400".equals(calls.get(0).get("failure_category"))
                    && ((Number) calls.get(0).get("retries")).longValue() == 0, "4xx failure audited without retry");
        } finally {
            server.stop(0);
        }
    }

    static void slotWaitAudited() throws Exception {
        var count = new AtomicInteger();
        var server = server(List.of(), count);
        try {
            var trail = new AuditTrail(Files.createTempDirectory("model-audit-slot-"), REQUEST);
            trail.runtime = new ModelRuntime(Map.of("LLM_MAX_CONCURRENCY", "1", "LLM_TIMEOUT_SECONDS", "30"));
            var box = new Toolbox(node("industry"), REQUEST);
            var settings = AgentScopeAgent.settings(env(server.getAddress().getPort(), "3"));
            var agent = new AgentScopeAgent(settings, box, trail, "只返回 ok");
            check(trail.runtime.slots.tryAcquire(), "hold the only slot");
            var started = new CountDownLatch(1);
            var done = new CountDownLatch(1);
            var error = new ArrayList<Throwable>();
            var thread = new Thread(() -> {
                started.countDown();
                try {
                    agent.reply("hi");
                } catch (Throwable failure) {
                    error.add(failure);
                } finally {
                    done.countDown();
                }
            });
            thread.start();
            check(started.await(5, TimeUnit.SECONDS), "worker started");
            Thread.sleep(150);
            trail.runtime.slots.release();
            check(done.await(10, TimeUnit.SECONDS), "worker finished");
            thread.join(1000);
            check(error.isEmpty(), "worker succeeded: " + error);
            var calls = lines(trail.root.resolve("diagnostics/industry/model-calls.jsonl"));
            check(calls.size() == 1 && ((Number) calls.get(0).get("slot_wait_ms")).longValue() >= 100,
                    "slot wait recorded: " + calls);
        } finally {
            server.stop(0);
        }
    }

    public static void main(String[] args) throws Exception {
        retryPolicy();
        retryThenSuccess();
        clientErrorNoRetry();
        slotWaitAudited();
        System.out.println("PASS retry policy, HTTP attempt audit, slot wait, 502 retry and 4xx fast-fail");
    }
}
