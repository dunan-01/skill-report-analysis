package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.library.LibraryStore;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.util.*;

/** 项目资料库服务端持久化：字段校验、顺序无关的幂等归档、聚合与报告链接。 */
public class LibraryStoreTest {
    static void check(boolean v, String m) { if (!v) throw new AssertionError(m); }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("library-store-test-");
        var store = new LibraryStore(root);
        String idA = "a".repeat(32), idB = "b".repeat(32), idC = "c".repeat(32);
        var request = new Request("DEMO001", "广州某莱汽车销售服务有限公司", "2025", "贷前尽调", "tester", "agentscope", map());

        // 字段校验：未知键、控制字符与超长文本都被拒绝。
        boolean rejectedUnknown = false, rejectedControl = false, rejectedLong = false;
        try { LibraryStore.parseFields(map("unknown", "x")); } catch (IllegalArgumentException e) { rejectedUnknown = true; }
        try { LibraryStore.parseFields(map("product", "车\n翼通")); } catch (IllegalArgumentException e) { rejectedControl = true; }
        try { LibraryStore.parseFields(map("purpose", "x".repeat(201))); } catch (IllegalArgumentException e) { rejectedLong = true; }
        check(rejectedUnknown && rejectedControl && rejectedLong, "library fields validated");
        var fields = LibraryStore.parseFields(map("product", "车翼通", "amount", "4,000万元", "data_scope", "已授权"));
        check(fields.size() == 3, "valid fields accepted");

        // 任务创建时先登记字段，此时尚未归档，不应出现在资料库。
        store.recordFields(idA, fields);
        check(arr(store.snapshot().get("projects")).isEmpty(), "pending fields are not shown before success");

        // 构造已成功的任务（服务端权威元数据）。
        var jobA = new Job(idA, request, root.resolve("tasks"), Support.now(), "");
        jobA.status = "succeeded"; jobA.finished = "2026-12-17T10:01:00+08:00";
        jobA.artifacts = Map.of("html", root.resolve("a.html"), "industry", root.resolve("a-industry.md"), "financial", root.resolve("a-financial.md"));
        store.archiveJob(jobA);
        store.archiveJob(jobA); // 重复归档幂等
        check(Files.isRegularFile(root.resolve("library.json")), "library persisted to runs directory");

        var first = obj(store.snapshot());
        check(arr(first.get("projects")).size() == 1, "one project after archive");
        var project = obj(arr(first.get("projects")).get(0));
        check("广州某莱汽车销售服务有限公司".equals(project.get("companyName")), "company name from server job");
        check("车翼通".equals(project.get("product")), "product from registered fields");
        check("4,000万元".equals(project.get("amount")), "amount from registered fields");
        check("2025".equals(project.get("period")), "period from server job");
        check(arr(project.get("runs")).size() == 1, "repeat archive stays one run");
        var run = obj(arr(project.get("runs")).get(0));
        check(((Number) run.get("reports")).intValue() == 2, "report count excludes merged html");
        check(("/api/jobs/" + idA + "/reports/html").equals(run.get("reportUrl")), "report link points to original report");
        check(("/workbench/" + idA).equals(run.get("workbenchUrl")), "workbench link points to original job");

        // 同客户同产品再次产出：归入同一项目并增加一次运行。
        var jobB = new Job(idB, request, root.resolve("tasks"), Support.now(), "");
        jobB.status = "succeeded"; jobB.finished = "2026-12-17T11:01:00+08:00";
        jobB.artifacts = Map.of("html", root.resolve("b.html"), "industry", root.resolve("b-industry.md"));
        store.recordFields(idB, LibraryStore.parseFields(map("product", "车翼通")));
        store.archiveJob(jobB);
        var merged = obj(store.snapshot());
        check(arr(merged.get("projects")).size() == 1, "same customer and product reuse project");
        check(arr(obj(arr(merged.get("projects")).get(0)).get("runs")).size() == 2, "new job adds a run");
        check(((Number) merged.get("total_runs")).intValue() == 2, "total runs aggregated");

        // 不同产品：独立项目。
        var jobC = new Job(idC, request, root.resolve("tasks"), Support.now(), "");
        jobC.status = "succeeded"; jobC.finished = "2026-12-17T12:01:00+08:00";
        jobC.artifacts = Map.of("html", root.resolve("c.html"), "industry", root.resolve("c-industry.md"));
        store.recordFields(idC, LibraryStore.parseFields(map("product", "其他产品")));
        store.archiveJob(jobC);
        check(arr(store.snapshot().get("projects")).size() == 2, "different product creates separate project");

        // 重启后从文件恢复，内容不变。
        var reloaded = new LibraryStore(root);
        check(arr(reloaded.snapshot().get("projects")).size() == 2, "archive survives restart");
        check(((Number) reloaded.snapshot().get("total_reports")).intValue() == 4, "report totals survive restart");

        // 未成功或无效编号不产生归档。
        var failed = new Job("d".repeat(32), request, root.resolve("tasks"), Support.now(), "");
        failed.status = "failed";
        store.archiveJob(failed);
        boolean rejectedId = false;
        try { store.recordFields("not-a-job-id", fields); } catch (IllegalArgumentException e) { rejectedId = true; }
        check(rejectedId && arr(store.snapshot().get("projects")).size() == 2, "failed job and bad id ignored");
        System.out.println("PASS library field validation, idempotent archive, grouping, links and persistence");
    }
}
