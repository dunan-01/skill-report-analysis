package com.credit.job;

import com.credit.library.InvestigationQa;
import com.credit.support.AuditTrail;
import com.credit.support.Support;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

/** 任务数据持有者。执行逻辑由 JobService 承担，这里只保留状态与产物。 */
public final class Job {
    public final String id;
    public final Support.Request r;
    public final AuditTrail trail;
    public final InvestigationQa qa;
    public final String started;
    public final String requestId;
    public volatile String status;
    public String singleAgent = "", parentId = "", providerMode = "";
    public volatile boolean stop;
    public volatile boolean timedOut;
    public Thread worker;
    public volatile String finished;
    public volatile String error;
    public volatile Map<String, Path> artifacts;

    public Job(Support.Request r, Path root) {
        this(UUID.randomUUID().toString().replace("-", ""), r, root, Support.now(), "");
    }

    public Job(String id, Support.Request r, Path root, String started, String requestId) {
        this.started = started;
        this.requestId = requestId;
        this.status = "queued";
        this.id = id;
        this.r = r;
        this.trail = new AuditTrail(root.resolve(id), r);
        this.qa = new InvestigationQa(id, r, trail);
    }
}
