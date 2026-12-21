package com.credit.library;
import com.credit.job.Job;
import com.credit.support.Support;
import static com.credit.support.Support.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;

/** 项目资料库的服务端持久化：以 jobId 为单位归档已成功产出的报告索引。
 *  报告正文仍留在各自 runs/<id>/ 目录，本文件只保存展示字段与跳转链接所需的元数据。
 *  展示字段在任务创建时提交，企业/报告期/报告数等由任务成功时服务端回填，两者顺序任意且幂等。 */
public final class LibraryStore {
    public static final int MAX_ENTRIES = 2000;
    public static final long MAX_FILE = 2_000_000L;
    public static final String DEFAULT_PRODUCT = "未标注产品";
    public static final List<String> FIELD_KEYS = List.of("product", "amount", "term", "purpose", "data_scope");
    public final Path root;
    public final Path file;

    public LibraryStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
        this.file = root.resolve("library.json");
    }

    /** 展示字段须为单行、不超过 200 字的文本，防止换行或控制字符破坏表格展示。 */
    public static String clean(Object value) {
        if (value == null) return "";
        String text = str(value).strip();
        if (text.codePointCount(0, text.length()) > 200 || text.chars().anyMatch(c -> c < 32))
            throw new IllegalArgumentException("资料库字段须为不超过200字的单行文本");
        return text;
    }

    /** 解析并校验前端提交的展示字段；未知键直接拒绝。 */
    public static Map<String, String> parseFields(Object input) {
        if (input == null) return Map.of();
        var source = obj(input);
        if (!FIELD_KEYS.containsAll(source.keySet())) throw new IllegalArgumentException("资料库字段无效");
        var result = new LinkedHashMap<String, String>();
        for (var key : FIELD_KEYS) {
            String value = clean(source.get(key));
            if (!value.isEmpty()) result.put(key, value);
        }
        return result;
    }

    private List<Map<String, Object>> load() {
        if (!Files.isRegularFile(file)) return new ArrayList<>();
        try {
            if (Files.size(file) > MAX_FILE) throw new IOException("资料库文件过大");
            var value = parse(Files.readString(file));
            if (!(value instanceof Map)) throw new IOException("资料库文件格式无效");
            var entries = new ArrayList<Map<String, Object>>();
            for (var item : arr(obj(value).get("entries"))) {
                var entry = obj(item);
                if (!str(entry.get("job_id")).matches("[0-9a-f]{32}")) continue;
                entries.add(new LinkedHashMap<>(entry));
            }
            return entries;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("资料库数据损坏，请检查 " + file + "。", e);
        }
    }

    private void save(List<Map<String, Object>> entries) {
        Path temp = null;
        try {
            Files.createDirectories(root);
            temp = Files.createTempFile(root, ".library-", ".tmp");
            Files.writeString(temp, json(map("version", 1, "entries", entries)));
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (temp != null) try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
        }
    }

    private static Map<String, Object> find(List<Map<String, Object>> entries, String jobId) {
        for (var entry : entries) if (jobId.equals(str(entry.get("job_id")))) return entry;
        return null;
    }

    private static Map<String, Object> blank(String jobId) {
        return map("job_id", jobId, "archived", false,
            "company_name", "", "company_id", "", "period", "", "scenario", "", "mode", "",
            "product", DEFAULT_PRODUCT, "amount", "", "term", "", "purpose", "", "data_scope", "",
            "at", "", "reports", 0);
    }

    /** 任务创建时登记展示字段；此时报告尚未产出，仅暂存，不对外展示。 */
    public synchronized void recordFields(String jobId, Map<String, String> fields) {
        if (jobId == null || !jobId.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("调查编号无效");
        var entries = load();
        var entry = find(entries, jobId);
        if (entry == null) { entry = blank(jobId); entries.add(entry); }
        for (var field : fields.entrySet()) entry.put(field.getKey(), field.getValue());
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
        save(entries);
    }

    /** 续跑/重新调查任务继承源任务的展示字段（产品、金额、期限、用途、数据口径）。 */
    public synchronized void inheritFields(String sourceId, String targetId) {
        if (sourceId == null || targetId == null || !targetId.matches("[0-9a-f]{32}")) return;
        var entries = load();
        var source = find(entries, sourceId);
        if (source == null) return;
        var entry = find(entries, targetId);
        if (entry == null) { entry = blank(targetId); entries.add(entry); }
        for (var key : FIELD_KEYS) entry.put(key, source.getOrDefault(key, ""));
        save(entries);
    }

    /** 任务成功时回填服务端权威元数据（企业、报告期、场景、报告数、时间），并标记可展示。
     *  企业等信息不从客户端取，避免伪造；重复调用不产生重复运行。 */
    public synchronized void archiveJob(Job job) {
        if (job == null || !"succeeded".equals(job.status)) return;
        var entries = load();
        var entry = find(entries, job.id);
        if (entry == null) { entry = blank(job.id); entries.add(entry); }
        var context = job.r.context();
        int reports = 0;
        if (job.artifacts != null) {
            for (var key : job.artifacts.keySet()) if (!"html".equals(key)) reports++;
        }
        entry.put("archived", true);
        entry.put("company_name", str(context.get("company_name")));
        entry.put("company_id", str(context.get("company_id")));
        entry.put("period", str(context.get("report_period")));
        entry.put("scenario", str(context.get("scenario")));
        entry.put("mode", job.r.mode());
        entry.put("at", job.finished == null ? Support.now() : job.finished);
        entry.put("reports", reports);
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
        save(entries);
    }

    /** 按“客户名称 + 产品”聚合已归档条目，附带原报告与工作台跳转链接。 */
    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> snapshot() {
        var entries = new ArrayList<Map<String, Object>>();
        for (var entry : load()) if (Boolean.TRUE.equals(entry.get("archived"))) entries.add(entry);
        entries.sort(Comparator.comparing((Map<String, Object> e) -> str(e.get("at"))).reversed());
        var projects = new LinkedHashMap<String, Map<String, Object>>();
        int totalRuns = 0, totalReports = 0;
        for (var entry : entries) {
            String company = str(entry.get("company_name"));
            String product = str(entry.get("product"));
            String key = company + "\u0000" + product;
            var project = projects.get(key);
            if (project == null) {
                project = map(
                    "companyName", company,
                    "product", product,
                    "amount", "", "term", "", "purpose", "", "dataScope", "",
                    "period", "", "scenario", "",
                    "updatedAt", str(entry.get("at")),
                    "runs", new ArrayList<Map<String, Object>>()
                );
                projects.put(key, project);
            }
            for (var pair : List.of(
                    new String[]{"amount", "amount"}, new String[]{"term", "term"},
                    new String[]{"purpose", "purpose"}, new String[]{"data_scope", "dataScope"},
                    new String[]{"period", "period"}, new String[]{"scenario", "scenario"})) {
                if (str(project.get(pair[1])).isEmpty()) project.put(pair[1], str(entry.get(pair[0])));
            }
            String jobId = str(entry.get("job_id"));
            int reports = entry.get("reports") instanceof Number number ? number.intValue() : 0;
            ((List<Map<String, Object>>) project.get("runs")).add(map(
                "jobId", jobId,
                "at", str(entry.get("at")),
                "reports", reports,
                "mode", str(entry.get("mode")),
                "reportUrl", "/api/jobs/" + jobId + "/reports/html",
                "workbenchUrl", "/workbench/" + jobId
            ));
            totalRuns++;
            totalReports += reports;
        }
        var result = new ArrayList<>(projects.values());
        result.sort(Comparator.comparing((Map<String, Object> p) -> str(p.get("updatedAt"))).reversed());
        return map("projects", result, "total_projects", result.size(),
                "total_runs", totalRuns, "total_reports", totalReports);
    }
}
