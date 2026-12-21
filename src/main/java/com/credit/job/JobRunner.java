package com.credit.job;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** 调查作业运行器：固定并发队列、超时调度与取消传递，不含任务生命周期/状态投影。 */
public final class JobRunner {
    /** 单个作业从提交到强制中断的秒数。 */
    public final int jobTimeoutSeconds;
    /** 并发上限（已受模型配额约束）。 */
    public final int concurrency;
    /** 供兼容门面读取的执行器（shutdown hook 使用）。 */
    public final ExecutorService runner;

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "job-timeout");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, ScheduledFuture<?>> timeouts = new ConcurrentHashMap<>();

    public JobRunner(int concurrency, int jobTimeoutSeconds) {
        this.concurrency = concurrency;
        this.jobTimeoutSeconds = jobTimeoutSeconds;
        this.runner = Executors.newFixedThreadPool(concurrency, r -> {
            var thread = new Thread(r, "job-worker");
            thread.setDaemon(false);
            return thread;
        });
    }

    /** 当前排队或运行中的作业数（并发门禁依据）。 */
    public long activeCount(Map<String, Job> jobs) {
        return jobs.values().stream()
                .filter(j -> Set.of("queued", "running").contains(j.status))
                .count();
    }

    /** 提交作业主体，并登记超时中断。 */
    public void execute(Job job, Runnable body) {
        var timeout = timer.schedule(() -> {
            if (!JobService.TERMINAL.contains(job.status) && !job.stop && !job.timedOut) {
                job.timedOut = true;
                if (job.worker != null) job.worker.interrupt();
            }
        }, jobTimeoutSeconds, TimeUnit.SECONDS);
        timeouts.put(job.id, timeout);
        runner.submit(body);
    }

    /** 取消作业：置停止标记并中断工作线程；超时调度在作业收尾时清理。 */
    public void cancel(Job job) {
        job.stop = true;
        if (job.worker != null) job.worker.interrupt();
    }

    /** 作业终态后移除超时计时，避免无谓触发。 */
    public void clearTimeout(String jobId) {
        var timeout = timeouts.remove(jobId);
        if (timeout != null) timeout.cancel(false);
    }

    public void shutdown() {
        runner.shutdown();
        timer.shutdownNow();
    }
}
