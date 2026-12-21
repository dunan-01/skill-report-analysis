package com.credit.agent;

import com.credit.support.AuditTrail;
import com.credit.support.ModelRuntime;
import com.credit.support.Support;
import io.agentscope.core.model.transport.HttpRequest;
import io.agentscope.core.model.transport.HttpResponse;
import io.agentscope.core.model.transport.HttpTransport;
import io.agentscope.core.model.transport.HttpTransportConfig;
import io.agentscope.core.model.transport.HttpTransportException;
import io.agentscope.core.model.transport.OkHttpTransport;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** 记录每次底层 HTTP 请求（含 SDK 重试）的开始/结束时间、状态码、耗时和可重试性。 */
final class AuditingTransport implements HttpTransport {
    private final HttpTransport delegate;
    private final AuditTrail trail;
    private final ModelRuntime runtime;
    private final String agentKey;
    private final Supplier<String> phase;
    private final AtomicLong sequence = new AtomicLong();

    AuditingTransport(HttpTransportConfig config, AuditTrail trail, ModelRuntime runtime,
                      String agentKey, Supplier<String> phase) {
        this.delegate = new OkHttpTransport(config);
        this.trail = trail;
        this.runtime = runtime;
        this.agentKey = agentKey;
        this.phase = phase;
    }

    @Override
    public HttpResponse execute(HttpRequest request) throws HttpTransportException {
        long seq = sequence.incrementAndGet();
        long started = System.nanoTime();
        String startedAt = Support.now();
        try {
            HttpResponse response = delegate.execute(request);
            int status = response.getStatusCode();
            boolean ok = response.isSuccessful();
            finish(seq, request, started, startedAt, ok ? "succeeded" : "failed", status, ok,
                    response.getBody() == null ? 0 : response.getBody().getBytes(StandardCharsets.UTF_8).length,
                    null);
            return response;
        } catch (RuntimeException failure) {
            finish(seq, request, started, startedAt, "failed", status(failure), false, 0, failure);
            throw failure;
        }
    }

    @Override
    public Flux<String> stream(HttpRequest request) {
        return Flux.defer(() -> {
            long seq = sequence.incrementAndGet();
            long started = System.nanoTime();
            String startedAt = Support.now();
            var logged = new AtomicBoolean(false);
            return delegate.stream(request)
                    .doOnComplete(() -> {
                        if (logged.compareAndSet(false, true))
                            finish(seq, request, started, startedAt, "succeeded", null, true, 0, null);
                    })
                    .doOnError(error -> {
                        if (logged.compareAndSet(false, true))
                            finish(seq, request, started, startedAt, "failed", status(error), false, 0, error);
                    })
                    .doOnCancel(() -> {
                        if (logged.compareAndSet(false, true))
                            finish(seq, request, started, startedAt, "cancelled", null, false, 0,
                                    new CancellationException("流式请求已取消"));
                    });
        });
    }

    private static Integer status(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause() == current ? null : current.getCause()) {
            if (current instanceof HttpTransportException transport && transport.getStatusCode() != null)
                return transport.getStatusCode();
            if (current instanceof io.agentscope.core.model.ModelHttpException http && http.getStatusCode() != null)
                return http.getStatusCode();
        }
        return null;
    }

    private void finish(long seq, HttpRequest request, long startedNanos, String startedAt,
                        String status, Integer statusCode, boolean success, int responseBytes, Throwable error) {
        long durationMs = (System.nanoTime() - startedNanos) / 1_000_000;
        String finishedAt = Support.now();
        String url = safeUrl(request.getUrl());
        String body = request.getBody();
        int requestBytes = body == null ? 0 : body.getBytes(StandardCharsets.UTF_8).length;
        boolean cancelled = error instanceof CancellationException || Thread.currentThread().isInterrupted();
        boolean retryable = !success && !cancelled
                && (error != null ? RetryPolicy.retryable(error)
                : statusCode != null && RetryPolicy.retryableStatus(statusCode));
        var record = Support.map(
                "request_seq", seq,
                "phase", phase.get(),
                "http_method", Objects.toString(request.getMethod(), ""),
                "url", url,
                "status_code", statusCode,
                "success", success,
                "retryable", retryable,
                "duration_ms", durationMs,
                "started_at", startedAt,
                "finished_at", finishedAt,
                "request_bytes", requestBytes,
                "response_bytes", responseBytes,
                "error_type", error == null ? "" : error.getClass().getSimpleName(),
                "error_category", error == null ? "" : RetryPolicy.category(error));
        runtime.recordHttp(agentKey, durationMs, statusCode, success);
        trail.diagnostic(agentKey, "http-attempts.jsonl", record);
        trail.emit(agentKey, "model:http", cancelled ? "cancelled" : success ? "succeeded" : "failed",
                "模型HTTP请求 #" + seq + (statusCode == null ? "" : " · HTTP " + statusCode),
                "request_seq", seq, "phase", record.get("phase"), "http_method", record.get("http_method"),
                "url", url, "status_code", statusCode, "retryable", retryable,
                "duration", durationMs / 1000.0, "duration_ms", durationMs,
                "started_at", startedAt, "finished_at", finishedAt,
                "request_bytes", requestBytes, "response_bytes", responseBytes,
                "error_type", record.get("error_type"), "error_category", record.get("error_category"));
    }

    private static String safeUrl(String raw) {
        try {
            URI uri = URI.create(Objects.toString(raw, ""));
            String scheme = uri.getScheme() == null ? "" : uri.getScheme() + "://";
            String host = uri.getHost() == null ? "" : uri.getHost();
            String port = uri.getPort() < 0 ? "" : ":" + uri.getPort();
            String path = uri.getPath() == null ? "" : uri.getPath();
            return scheme + host + port + path;
        } catch (RuntimeException invalid) {
            return "(invalid-url)";
        }
    }

    @Override
    public void close() {
        delegate.close();
    }
}
