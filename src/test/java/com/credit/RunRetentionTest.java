package com.credit;
import com.credit.job.Job;
import com.credit.support.Support;
import com.credit.job.JobStore;
import com.credit.job.RunRetention;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static com.credit.support.Support.map;

/** runs/ 保留策略：只归档超过次数且超过天数的历史任务，保留期内的目录不受影响。 */
public final class RunRetentionTest {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    private static Job job(Path root, String id, int daysOld) throws Exception {
        var request = new Support.Request("DEMO" + id.substring(0, 4), "归档测试企业", "2025",
                "贷前尽调", "tester", "agentscope", map());
        var job = new Job(id, request, root, Support.now(), "");
        job.status = "succeeded";
        job.finished = OffsetDateTime.now(ZoneOffset.ofHours(8)).minusDays(daysOld).toString();
        Files.writeString(job.trail.root.resolve("kept.txt"), "run-" + id);
        new JobStore(root).save(job);
        return job;
    }

    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory("credit-retention-");
        var recent = job(root, "a".repeat(32), 1);
        var old = job(root, "b".repeat(32), 60);
        var older = job(root, "c".repeat(32), 90);

        var retention = new RunRetention(root, Map.of("RUNS_RETENTION_COUNT", "1", "RUNS_RETENTION_DAYS", "0"));
        retention.apply(Map.of());

        check(Files.isDirectory(root.resolve(recent.id)), "recent run retained by count");
        check(!Files.exists(root.resolve(old.id)), "old run removed from active directory");
        check(!Files.exists(root.resolve(older.id)), "older run removed from active directory");
        Path zip = root.resolve("archive/" + old.id + ".zip");
        check(Files.isRegularFile(zip), "archived run written as zip");
        try (var archive = new java.util.zip.ZipFile(zip.toFile())) {
            check(archive.getEntry("job.json") != null && archive.getEntry("kept.txt") != null,
                    "archive keeps job metadata and artifacts");
        }
        var index = Support.obj(Support.parse(Files.readString(root.resolve("archive/archive.json"))));
        check(Support.obj(index.get("entries")).size() == 2, "archive index records both runs");

        // 天数策略独立生效：次数上限为 0 时，仍在保留期内的任务不归档。
        var dayRoot = Files.createTempDirectory("credit-retention-days-");
        var fresh = job(dayRoot, "d".repeat(32), 1);
        new RunRetention(dayRoot, Map.of("RUNS_RETENTION_COUNT", "0", "RUNS_RETENTION_DAYS", "7"))
                .apply(Map.of());
        check(Files.isDirectory(dayRoot.resolve(fresh.id)), "run inside day window retained");

        System.out.println("PASS " + checks + " run retention and archive assertions");
    }
}
