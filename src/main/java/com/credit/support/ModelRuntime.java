package com.credit.support;
import static com.credit.support.Support.*;
import java.util.*;
import java.util.concurrent.Semaphore;

/** 任务内模型调用配额与调用统计。Token 仅统计 SDK 实际返回的用量。 */
public final class ModelRuntime {
    public final int maxConcurrency;
    public final Semaphore slots;
    public final int timeoutSeconds;
    private final Map<String,Object> agents = map();

    public ModelRuntime(Map<String,String> env) {
        maxConcurrency = setting(env,"LLM_MAX_CONCURRENCY",3,32);
        slots = new Semaphore(maxConcurrency,true);
        timeoutSeconds = setting(env,"LLM_TIMEOUT_SECONDS",1800,86400);
    }

    private static int setting(Map<String,String> env,String key,int fallback,int max) {
        try {
            int n = Integer.parseInt(env.getOrDefault(key,""+fallback).strip());
            if (n>=1 && n<=max) return n;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException(key+" 须为 1 至 "+max+" 的整数");
    }

    public synchronized void record(String agent,long ms,boolean success,io.agentscope.core.model.ChatUsage usage) {
        record(agent,ms,success,usage,0,0);
    }

    /** 记录一次 Java 层模型调用：耗时、槽位等待、底层 HTTP 尝试次数和 Token。 */
    public synchronized void record(String agent,long ms,boolean success,
                                    io.agentscope.core.model.ChatUsage usage,
                                    long slotWaitMs,long httpRequests) {
        var stats = obj(agents.computeIfAbsent(agent,k -> map()));
        stats.merge("calls",1L,ModelRuntime::add);
        stats.merge("duration_ms",ms,ModelRuntime::add);
        stats.merge("slot_wait_ms",Math.max(0,slotWaitMs),ModelRuntime::add);
        stats.merge("http_requests",(long)Math.max(0,httpRequests),ModelRuntime::add);
        if (httpRequests>1) stats.merge("retries",(long)(httpRequests-1),ModelRuntime::add);
        if (!success) stats.merge("errors",1L,ModelRuntime::add);
        if (usage==null) stats.merge("usage_unavailable",1L,ModelRuntime::add);
        else {
            stats.merge("input_tokens",(long)usage.getInputTokens(),ModelRuntime::add);
            stats.merge("output_tokens",(long)usage.getOutputTokens(),ModelRuntime::add);
        }
    }

    /** 记录一次底层 HTTP 尝试，由传输层逐次调用；SDK 内部重试也会分别计数。 */
    public synchronized void recordHttp(String agent,long ms,Integer status,boolean success) {
        var stats = obj(agents.computeIfAbsent(agent,k -> map()));
        stats.merge("http_calls",1L,ModelRuntime::add);
        stats.merge("http_duration_ms",Math.max(0,ms),ModelRuntime::add);
        if (!success) stats.merge("http_failures",1L,ModelRuntime::add);
        if (status!=null) {
            var byStatus = obj(stats.computeIfAbsent("http_status",k -> map()));
            byStatus.merge(String.valueOf(status),1L,ModelRuntime::add);
        }
    }

    public synchronized long httpCount(String agent) {
        var stats = obj(agents.get(agent));
        Object n = stats.get("http_calls");
        return n instanceof Number value ? value.longValue() : 0L;
    }

    /** 任务级并发容量审计：用于判断耗时来自排队等槽位还是模型生成/重试。 */
    public synchronized Map<String, Object> capacity() {
        long calls = 0, http = 0, retries = 0, duration = 0, slotWait = 0, errors = 0;
        for (Object value : agents.values()) {
            var stats = obj(value);
            calls += number(stats.get("calls"));
            http += number(stats.get("http_requests"));
            retries += number(stats.get("retries"));
            duration += number(stats.get("duration_ms"));
            slotWait += number(stats.get("slot_wait_ms"));
            errors += number(stats.get("errors"));
        }
        long elapsed = duration + slotWait;
        return map("max_concurrency", maxConcurrency, "timeout_seconds", timeoutSeconds,
                "model_calls", calls, "http_requests", http, "retries", retries,
                "model_duration_ms", duration, "slot_wait_ms", slotWait, "errors", errors,
                "slot_wait_ratio", elapsed == 0 ? 0.0d : Math.round(slotWait * 10000.0d / elapsed) / 10000.0d);
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static Object add(Object a,Object b) { return (Long)a+(Long)b; }
    public synchronized Object snapshot() { return parse(json(agents)); }
}
