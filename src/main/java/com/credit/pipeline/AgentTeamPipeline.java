package com.credit.pipeline;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import com.credit.data.DataProvider;
import com.credit.agent.Agents;
import com.credit.agent.Handoff;
import com.credit.agent.SkillExecution;
import static com.credit.support.Support.NODES;

import io.agentscope.harness.agent.team.*;
import io.agentscope.harness.agent.filesystem.remote.store.InMemoryStore;

import java.util.*;
import java.util.concurrent.*;

import reactor.core.publisher.Mono;

/** AgentScope AgentTeams 团队编排管道。使用 TeamClient 创建任务板、按依赖调度技能、管理任务状态。
 *  由 Analysis.pipeline 调用，SDK 任务板管理依赖和任务状态。 */
public final class AgentTeamPipeline {

    private static final String TEAM = "investigation";

    /** AgentTeams 客户端（LocalTeamClient 或远程实现） */
    public final TeamClient client;

    /** 按拓扑序排列的节点列表 */
    private final List<Support.Node> nodes;

    /** 技能执行回调 */
    private final SkillRunner runner;

    /** 节点 key → 任务 ID */
    private final Map<String, String> taskIds = new LinkedHashMap<>();

    /** 任务 ID → 节点 key */
    private final Map<String, String> nodeKeys = new LinkedHashMap<>();

    private String namespace;

    /** 技能执行接口：调 Agents.run() 执行业务逻辑 */
    public interface SkillRunner {
        public Agents.Result run(Support.Node node, Support.Request request,
                          Map<String, String> upstreamReports, AuditTrail audit,
                          Map<String, String> config) throws Exception;
    }

    /** 单个节点的执行结果（成功或失败） */
    private record Outcome(Support.Node node, Agents.Result result,
                           Exception failure, double duration) {}

    public AgentTeamPipeline() {
        this(NODES, new LocalTeamClient(new InMemoryStore()), Agents::run);
    }

    public AgentTeamPipeline(DataProvider provider) {
        this(NODES, new LocalTeamClient(new InMemoryStore()),
                (node, request, upstream, audit, config) -> Agents.run(node, request, upstream, audit, config, provider));
    }

    public AgentTeamPipeline(List<Support.Node> nodes, TeamClient client, SkillRunner runner) {
        this.nodes = List.copyOf(nodes);
        this.client = Objects.requireNonNull(client);
        this.runner = Objects.requireNonNull(runner);
    }

    private List<Support.Node> orderedNodes() {
        Map<String, Support.Node> map = new LinkedHashMap<>();
        for (Support.Node node : nodes) {
            if (node.key().isBlank() || map.putIfAbsent(node.key(), node) != null) {
                throw new IllegalArgumentException("Duplicate or blank node key: " + node.key());
            }
        }
        if (map.isEmpty()) {
            throw new IllegalArgumentException("分析管道至少需要一个技能");
        }
        List<Support.Node> result = new ArrayList<>();
        Set<String> visiting = new HashSet<>();
        Set<String> visited = new HashSet<>();
        for (String key : map.keySet()) {
            visit(key, map, visiting, visited, result);
        }
        return result;
    }

    private static void visit(String key, Map<String, Support.Node> map,
                              Set<String> visiting, Set<String> visited,
                              List<Support.Node> result) {
        Support.Node node = map.get(key);
        if (node == null) {
            throw new IllegalArgumentException("上游节点未定义: " + key);
        }
        if (visiting.contains(key)) {
            throw new IllegalArgumentException("依赖循环检测到: " + key);
        }
        if (!visited.add(key)) {
            return;
        }
        visiting.add(key);
        for (String up : node.upstream()) {
            visit(up, map, visiting, visited, result);
        }
        visiting.remove(key);
        result.add(node);
    }

    private void createBoard(List<Support.Node> ordered, AuditTrail audit) {
        namespace = audit.id;
        client.createTeam(new TeamCreateSpec(
                TEAM,
                namespace,
                "执行本次企业的" + ordered.size() + "技能调查",
                "analysis_dispatcher",
                "依照固定依赖图执行，不额外调用调度模型。",
                ordered.stream().map(n -> new TeamMemberSpec(
                        n.key(), n.skill(), n.label(), "byo")).toList()
        )).block();

        for (Support.Node node : ordered) {
            List<String> blockedBy = node.upstream().stream()
                    .map(k -> Objects.requireNonNull(taskIds.get(k)))
                    .toList();

            TeamTask task = Objects.requireNonNull(
                    client.createTask(namespace, TEAM, node.key(),
                            node.label(), blockedBy, node.key()).block()
            );
            taskIds.put(node.key(), task.taskId());
            nodeKeys.put(task.taskId(), node.key());

            if (!node.upstream().isEmpty()) {
                audit.emit(node.key(), "dependencies", "waiting",
                        "等待所有必需上游完成",
                        "upstream", node.upstream(),
                        "team_task_id", task.taskId(),
                        "blocked_by", blockedBy);
            }
        }

        audit.emit("system", "team", "running", "官方 AgentTeams 任务板已创建",
                "scheduler", "agentscope-java-agentteams",
                "team_namespace", namespace,
                "team_name", TEAM,
                "task_count", nodes.size());
    }

    public Map<String, Agents.Result> run(Support.Request request, AuditTrail audit,
                                   Map<String, String> config) throws Exception {
        List<Support.Node> ordered = orderedNodes();
        createBoard(ordered, audit);

        ExecutorService pool = Executors.newFixedThreadPool(nodes.size(), task -> { var thread = new Thread(task,"investigation-worker"); thread.setDaemon(true); return thread; });
        CompletionService<Outcome> cs = new ExecutorCompletionService<>(pool);
        List<Future<Outcome>> futures = new ArrayList<>();
        Set<String> submitted = new HashSet<>();
        Map<String, Agents.Result> results = new LinkedHashMap<>();
        Set<String> failedKeys = new LinkedHashSet<>();
        Exception branchFailure = null;
        Exception failedException = null;
        int pending = 0;

        try {
            while (results.size() < nodes.size()) {
                for (Support.Node node : nodes) {
                    if (submitted.contains(node.key()) || !results.keySet().containsAll(node.upstream())) continue;

                    List<TeamTask> claimable = Objects.requireNonNull(
                            client.listClaimableTasks(namespace, TEAM, node.key()).block()
                    );
                    for (TeamTask t : claimable) {
                        if (!t.taskId().equals(taskIds.get(node.key()))) continue;

                        client.claimTask(namespace, TEAM, t.taskId(),
                                node.key(), t.version()).block();

                        Map<String, String> upstreamReports = upstreamReports(node);
                        submitted.add(node.key());
                        pending++;
                        futures.add(cs.submit(() -> execute(node, request,
                                upstreamReports, audit, config)));
                    }
                }

                if (pending == 0 && branchFailure != null) {
                    // 未完成的上游不进入交付。保留独立结果，由调查层标记为部分完成。
                    for (var entry : results.entrySet()) {
                        Support.write(audit.root.resolve("diagnostics").resolve(entry.getKey()).resolve("partial.md"),
                                entry.getValue().report());
                    }
                    audit.partial = Map.copyOf(results);
                    throw branchFailure;
                }
                if (pending == 0) {
                    throw new IllegalStateException("AgentTeams 无可执行任务，任务图未能完成");
                }

                Outcome outcome = cs.take().get();
                pending--;
                Support.Node n = outcome.node();

                if (outcome.failure() != null) {
                    failedKeys.add(n.key());
                    client.failTask(namespace, TEAM,
                            taskIds.get(n.key()),
                            Support.redact(Objects.toString(
                                    outcome.failure().getMessage(), "技能执行失败"))).block();
                    audit.emit(n.key(), "agent", "failed",
                            "智能体执行失败，请查看具体步骤或本地诊断",
                            "team_task_id", taskIds.get(n.key()),
                            "team_task_state", "failed");
                    if (outcome.failure() instanceof SkillExecution.InvalidStep
                            || (outcome.failure() instanceof java.io.IOException && (Agents.writerTimeout(outcome.failure())
                                || Support.str(outcome.failure().getMessage()).startsWith("AgentScope")
                                || "模型返回空报告".equals(outcome.failure().getMessage())))) {
                        if (branchFailure == null) branchFailure = outcome.failure();
                        continue;
                    }
                    throw outcome.failure();
                }

                var handoff = Handoff.encode(n.key(),outcome.result());
                Support.write(audit.root.resolve("handoffs/"+n.key()+".json"),handoff);
                client.completeTask(namespace, TEAM, taskIds.get(n.key()), handoff).block();
                results.put(n.key(), outcome.result());
                // 单技能报告随 agent 完成即时写盘，运行中的工作台即可逐份查看。
                try {
                    audit.publishReport(n.key(), outcome.result().report());
                } catch (Exception reportError) {
                    audit.emit(n.key(), "report", "limited",
                            "单技能报告即时保存失败，最终报告仍会统一归档",
                            "reason", Support.redact(Support.str(reportError.getMessage())));
                }
                audit.emit(n.key(), "agent", outcome.result().limited() ? "limited" : "succeeded",
                        outcome.result().limited() ? "受限稿已交接，须人工复核" : "智能体分析及报告校验完成",
                        "duration", outcome.duration(),
                        "team_task_id", taskIds.get(n.key()),
                        "team_task_state", "completed");
            }
            return results;
        } catch (Exception e) {
            failedException = e;
            if (e instanceof ExecutionException ee && ee.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        } finally {
            boolean interrupted = Thread.interrupted();
            if (failedException != null) {
                futures.forEach(f -> f.cancel(true));
                publishCancelled(results,submitted,failedKeys,audit);
            }
            pool.shutdownNow();
            try {
                if (!pool.awaitTermination(5, TimeUnit.SECONDS))
                    audit.emit("system","cleanup","limited","部分模型请求未及时退出，调查将按失败结果结束");
            } catch (InterruptedException ie) { interrupted = true; }
            boolean succeeded = failedException == null;
            var cleanup = Executors.newSingleThreadExecutor(task -> {var thread=new Thread(task,"investigation-cleanup");thread.setDaemon(true);return thread;});
            var ending = cleanup.submit(() -> {
                if (!succeeded) cancelRemaining(results, submitted, null, audit);
                client.completeTeam(namespace,TEAM).block();
                saveBoard(audit,succeeded);
            });
            try { ending.get(5,TimeUnit.SECONDS); }
            catch (Exception error) {
                ending.cancel(true);
                audit.emit("system","cleanup","limited","任务板清理未完成，已停止等待；原始调查结果保留");
                if (error instanceof InterruptedException) interrupted=true;
            } finally {
                cleanup.shutdownNow();
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private Map<String, String> upstreamReports(Support.Node node) {
        Map<String, TeamTask> taskMap = new HashMap<>();
        for (TeamTask t : Objects.requireNonNull(
                client.listTasks(namespace, TEAM).block())) {
            taskMap.put(t.taskId(), t);
        }
        Map<String, String> reports = new LinkedHashMap<>();
        for (String up : node.upstream()) {
            TeamTask t = taskMap.get(taskIds.get(up));
            if (t == null || !"completed".equals(t.state())) {
                throw new IllegalStateException(
                        "上游节点 " + up + " 未完成，无法获取报告");
            }
            reports.put(up, t.result());
        }
        return Collections.unmodifiableMap(reports);
    }

    Map<String,Agents.Result> runSingle(SingleAgentRun single, Support.Request request,
                                        AuditTrail audit, Map<String,String> config) throws Exception {
        single.publish(audit);
        var node = Support.node(single.target());
        var upstream = new LinkedHashMap<String,String>();
        for (String key : node.upstream()) upstream.put(key, Objects.requireNonNull(single.handoffs().get(key)));
        var outcome = execute(node, request, Collections.unmodifiableMap(upstream), audit, config);
        if (outcome.failure() != null) {
            audit.emit(node.key(), "agent", outcome.failure() instanceof InterruptedException ? "cancelled" : "failed",
                    "单项重新调查未完成，原调查保留");
            throw outcome.failure();
        }
        var result = outcome.result();
        Support.write(audit.root.resolve("handoffs/"+node.key()+".json"),Handoff.encode(node.key(),result));
        audit.publishReport(node.key(), result.report());
        audit.emit(node.key(), "agent", result.limited() ? "limited" : "succeeded",
                result.limited() ? "单项重新调查完成，受限稿须人工复核" : "单项重新调查完成",
                "duration", outcome.duration());
        return Map.of(node.key(), result);
    }

    private Outcome execute(Support.Node node, Support.Request request,
                            Map<String, String> upstreamReports,
                            AuditTrail audit, Map<String, String> config) {
        long start = System.nanoTime();
        try {
            if (!node.upstream().isEmpty()) {
                audit.emit(node.key(), "dependencies", "succeeded",
                        "必需上游全部完成，结构化结果已传入",
                        "upstream", node.upstream(),
                        "team_task_id", taskIds.get(node.key()));
            }
            Map<String, Object> upstreamMeta = Support.map();
            upstreamReports.forEach((k, v) -> {
                upstreamMeta.put(k, Support.map(
                        "characters", v.codePointCount(0, v.length()),
                        "sha256", Support.sha(v)
                ));
            });
            audit.emit(node.key(), "agent", "running", "智能体开始执行",
                    "input_refs", Support.map(
                            "user_materials_present", !request.materials().isEmpty(),
                            "user_materials_sha256",
                            Support.sha(Support.json(new TreeMap<>(request.materials()))),
                            "upstream", upstreamMeta
                    ),
                    "team_task_id", taskIds.get(node.key()),
                    "team_task_state", "in_progress");

            Agents.Result result = runner.run(node, request,
                    upstreamReports, audit, config);
            return new Outcome(node, result, null,
                    (System.nanoTime() - start) / 1.0E9);
        } catch (Exception e) {
            return new Outcome(node, null, e,
                    (System.nanoTime() - start) / 1.0E9);
        }
    }

    private void cancelRemaining(Map<String, Agents.Result> results,
                                 Set<String> submitted, String failedKey,
                                 AuditTrail audit) {
        for (TeamTask t : Objects.requireNonNull(
                client.listTasks(namespace, TEAM).block())) {
            if (!TeamTask.isTerminal(t.state())) {
                client.failTask(namespace, TEAM, t.taskId(),
                        "调查中断，任务取消；SDK 无独立 cancelled 状态。").block();
            }
        }
    }

    private void publishCancelled(Map<String, Agents.Result> results, Set<String> submitted, Set<String> failedKeys, AuditTrail audit) {
        for (Support.Node node : nodes) {
            if (results.containsKey(node.key())) continue;
            if (failedKeys.contains(node.key())) continue;
            if (!submitted.contains(node.key()) && !node.upstream().isEmpty()) {
                audit.emit(node.key(), "dependencies", "cancelled",
                        "必需上游未能交付，当前节点不启动");
            }
            audit.emit(node.key(), "agent", "cancelled",
                    "其他分支失败或调查中断，当前节点已取消",
                    "team_task_id", taskIds.get(node.key()),
                    "team_task_state", "failed");
        }
    }

    private void saveBoard(AuditTrail audit, boolean succeeded) {
        List<Map<String, Object>> taskEntries = new ArrayList<>();
        for (TeamTask t : Objects.requireNonNull(
                client.listTasks(namespace, TEAM).block())) {
            Map<String, Object> entry = Support.map(
                    "skill_key", nodeKeys.get(t.taskId()),
                    "task_id", t.taskId(),
                    "owner", t.owner(),
                    "state", t.state(),
                    "blocked_by", t.blockedBy(),
                    "version", t.version()
            );
            if ("completed".equals(t.state())) {
                entry.put("report_sha256", Support.sha(t.result()));
                entry.put("report_characters",
                        t.result().codePointCount(0, t.result().length()));
            } else {
                entry.put("reason", Support.redact(t.result()));
            }
            taskEntries.add(entry);
        }
        java.nio.file.Path path = audit.root.resolve("diagnostics/team-board.json");
        Support.write(path, Support.json(Support.map(
                "scheduler", "agentscope-java-agentteams",
                "client_class", client.getClass().getName(),
                "namespace", namespace,
                "team", TEAM,
                "status", succeeded ? "succeeded" : "failed",
                "tasks", taskEntries
        )));
        audit.emit("system", "team",
                succeeded ? "succeeded" : "failed",
                "官方 AgentTeams 任务状态已归档",
                "scheduler", "agentscope-java-agentteams",
                "team_namespace", namespace,
                "team_name", TEAM,
                "artifact_ref", path.toString());
    }
}
