package com.credit.job;
import com.credit.job.Job;
import com.credit.support.Support;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.credit.support.Support.map;
import static com.credit.support.Support.obj;
import static com.credit.support.Support.parse;
import static com.credit.support.Support.str;

/** runs/ 保留策略：保留最近 N 次或 N 天内任务，其余压缩归档后释放工作目录。
 *  只处理根目录下一级、ID 为 32 位 hex、含 job.json 且当前未运行的任务目录。 */
public final class RunRetention {

    public static final int DEFAULT_COUNT = 20;
    public static final int DEFAULT_DAYS = 30;

    public final int count;
    public final int days;
    public final Path root;
    public final Path archive;

    public RunRetention(Path root, Map<String, String> env) {
        this.root = root.toAbsolutePath().normalize();
        this.count = setting(env, "RUNS_RETENTION_COUNT", DEFAULT_COUNT, 1000);
        this.days = setting(env, "RUNS_RETENTION_DAYS", DEFAULT_DAYS, 3650);
        if (count < 1 && days < 1)
            throw new IllegalArgumentException("RUNS_RETENTION_COUNT 与 RUNS_RETENTION_DAYS 不能同时为 0");
        Path configured = Path.of(env.getOrDefault("RUNS_ARCHIVE_DIR", "archive").strip()).normalize();
        if (configured.isAbsolute() || configured.toString().isEmpty())
            throw new IllegalArgumentException("RUNS_ARCHIVE_DIR 须为 runs 目录下的相对路径");
        this.archive = root.resolve(configured).normalize();
        if (!archive.startsWith(root))
            throw new IllegalArgumentException("RUNS_ARCHIVE_DIR 不能指向 runs 目录之外");
    }

    public synchronized void apply(Map<String, Job> jobs) {
        var candidates = new ArrayList<Path>();
        try (var dirs = Files.newDirectoryStream(root)) {
            for (Path dir : dirs) {
                String id = dir.getFileName().toString();
                if (!id.matches("[0-9a-f]{32}") || !Files.isDirectory(dir) || Files.isSymbolicLink(dir)) continue;
                if (!Files.isRegularFile(dir.resolve("job.json"))) continue;
                var active = jobs.get(id);
                if (active != null && !JobService.TERMINAL.contains(active.status)) continue;
                candidates.add(dir);
            }
        } catch (IOException e) {
            System.err.println("[runs] 扫描调查目录失败，跳过归档。");
            return;
        }
        candidates.sort(Comparator.comparingLong(RunRetention::lastUsed).reversed());
        for (int i = 0; i < candidates.size(); i++) {
            Path dir = candidates.get(i);
            boolean keepByCount = i < count;
            boolean keepByDays = days > 0 && ageDays(dir) <= days;
            if (keepByCount || keepByDays) continue;
            try { archive(dir); }
            catch (Exception e) {
                System.err.println("[" + dir.getFileName() + "] 归档失败，原目录保留。");
            }
        }
    }

    private void archive(Path dir) throws IOException {
        String id = dir.getFileName().toString();
        Files.createDirectories(archive);
        Path zip = archive.resolve(id + ".zip");
        if (!Files.isRegularFile(zip)) {
            Path temp = Files.createTempFile(archive, ".archive-", ".zip");
            try {
                try (var zos = new ZipOutputStream(Files.newOutputStream(temp));
                     var files = Files.walk(dir)) {
                    for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                        String name = dir.relativize(file).toString().replace('\\', '/');
                        zos.putNextEntry(new ZipEntry(name));
                        Files.copy(file, zos);
                        zos.closeEntry();
                    }
                }
                try {
                    Files.move(temp, zip, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(temp, zip, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        }
        deleteTree(dir);
        record(id);
    }

    private void record(String id) {
        Path index = archive.resolve("archive.json");
        var entries = new java.util.LinkedHashMap<String, Object>();
        if (Files.isRegularFile(index)) {
            try {
                if (Files.size(index) <= 1_000_000)
                    entries.putAll(obj(parse(Files.readString(index))));
            } catch (Exception ignored) { }
        }
        entries.put(id, map("archived_at", Support.now(), "zip", id + ".zip"));
        Support.write(index, Support.json(map("entries", entries)));
    }

    private static void deleteTree(Path dir) throws IOException {
        try (var paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (Files.isSymbolicLink(path)) Files.deleteIfExists(path);
                else Files.deleteIfExists(path);
            }
        }
    }

    private static long lastUsed(Path dir) {
        try {
            var value = obj(parse(Files.readString(dir.resolve("job.json"))));
            String finished = str(value.get("finished_at"));
            if (!finished.isEmpty()) return OffsetDateTime.parse(finished).toInstant().toEpochMilli();
        } catch (Exception ignored) { }
        try { return Files.getLastModifiedTime(dir).toMillis(); }
        catch (IOException e) { return 0L; }
    }

    private static int ageDays(Path dir) {
        long age = System.currentTimeMillis() - lastUsed(dir);
        return (int) Math.max(0, age / 86_400_000L);
    }

    private static int setting(Map<String, String> env, String key, int fallback, int max) {
        try {
            int n = Integer.parseInt(env.getOrDefault(key, "" + fallback).strip());
            if (n >= 0 && n <= max) return n;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException(key + " 须为 0 至 " + max + " 的整数");
    }
}
