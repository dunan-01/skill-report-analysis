package com.credit;

import static com.credit.Support.*;
import java.util.*;
import java.util.concurrent.Semaphore;

/** 任务内模型调用配额。Token 仅统计 SDK 实际返回的用量。 */
final class ModelRuntime {
    final Semaphore slots;
    final int timeoutSeconds;
    private final Map<String,Object> agents = map();

    ModelRuntime(Map<String,String> env) {
        slots = new Semaphore(setting(env,"LLM_MAX_CONCURRENCY",3,32),true);
        timeoutSeconds = setting(env,"LLM_TIMEOUT_SECONDS",1800,86400);
    }

    private static int setting(Map<String,String> env,String key,int fallback,int max) {
        try {
            int n = Integer.parseInt(env.getOrDefault(key,""+fallback).strip());
            if (n>=1 && n<=max) return n;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException(key+" 须为 1 至 "+max+" 的整数");
    }

    synchronized void record(String agent,long ms,boolean success,io.agentscope.core.model.ChatUsage usage) {
        var stats = obj(agents.computeIfAbsent(agent,k -> map()));
        stats.merge("calls",1L,ModelRuntime::add);
        stats.merge("duration_ms",ms,ModelRuntime::add);
        if (!success) stats.merge("errors",1L,ModelRuntime::add);
        if (usage==null) stats.merge("usage_unavailable",1L,ModelRuntime::add);
        else {
            stats.merge("input_tokens",(long)usage.getInputTokens(),ModelRuntime::add);
            stats.merge("output_tokens",(long)usage.getOutputTokens(),ModelRuntime::add);
        }
    }

    private static Object add(Object a,Object b) { return (Long)a+(Long)b; }
    synchronized Object snapshot() { return parse(json(agents)); }
}
