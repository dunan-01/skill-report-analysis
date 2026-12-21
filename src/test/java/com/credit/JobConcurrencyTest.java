package com.credit;
import com.credit.support.Support;

import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.credit.support.Support.map;

/** 作业层并发门禁：默认并发、受模型配额约束、超限拒绝与超时配置。 */
public final class JobConcurrencyTest {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    private static Support.Request request(String suffix) {
        return new Support.Request("DEMO" + suffix, "并发测试企业" + suffix, "2025", "贷前尽调", "tester", "agentscope", map());
    }

    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory("credit-concurrency-");
        var app = new Main(root, Map.of("JOB_CONCURRENCY", "2", "JOB_TIMEOUT_SECONDS", "90"));
        check(app.jobConcurrency == 2, "configured job concurrency");
        check(app.jobTimeoutSeconds == 90, "configured job timeout");
        var gate = new CountDownLatch(1);
        app.runner.submit(() -> await(gate));
        app.runner.submit(() -> await(gate));
        try {
            var first = app.create(request("1"));
            var second = app.create(request("2"));
            check(first.status.equals("queued") && second.status.equals("queued"), "two investigations accepted concurrently");
            try {
                app.create(request("3"));
                throw new AssertionError("third investigation should be rejected at concurrency limit");
            } catch (IllegalStateException limit) {
                check(limit.getMessage().contains("并发上限 2"), "concurrency limit reported to caller");
            }
            check(app.jobs.size() == 2, "rejected submission creates no task");
        } finally {
            gate.countDown();
            app.shutdown();
            check(app.runner.awaitTermination(60, TimeUnit.SECONDS), "queued jobs finish after gates open");
        }

        var clamped = new Main(Files.createTempDirectory("credit-clamp-"),
                Map.of("JOB_CONCURRENCY", "8", "LLM_MAX_CONCURRENCY", "2"));
        try { check(clamped.jobConcurrency == 2, "job concurrency cannot exceed model concurrency"); }
        finally { clamped.shutdown(); }

        try {
            new Main(Files.createTempDirectory("credit-timeout-invalid-"), Map.of("JOB_TIMEOUT_SECONDS", "0"));
            throw new AssertionError("invalid timeout accepted");
        } catch (IllegalArgumentException invalid) {
            check(invalid.getMessage().contains("JOB_TIMEOUT_SECONDS"), "invalid timeout rejected at startup");
        }

        System.out.println("PASS " + checks + " job concurrency and timeout assertions");
    }

    private static void await(CountDownLatch latch) {
        try { latch.await(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
