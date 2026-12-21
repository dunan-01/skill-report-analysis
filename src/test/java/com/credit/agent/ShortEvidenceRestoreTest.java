package com.credit.agent;

import com.credit.job.Job;
import com.credit.support.AuditTrail;
import java.nio.file.Files;
import java.util.*;
import static com.credit.support.Support.*;

/** 断点恢复后短编号不得复用错位：E001 仍指向恢复前的同一字段，新编号继续递增。 */
public class ShortEvidenceRestoreTest {
    static void check(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }

    public static void main(String[] args) throws Exception {
        var request = new Request("DEMO001", "短编号验证企业", "2025", "贷前尽调", "tester", "agentscope", map());
        var root = Files.createTempDirectory("short-id-");
        var job = new Job(request, root);
        var node = node("industry");
        var steps = Skills.steps(node);

        // 首次会话：模型看到的 evidence_ids 是 E001.. 短编号。
        var first = new Toolbox(node, request);
        AgentScopeAgent.prepareRequiredData(first, job.trail);
        var view = ModelContext.stepTools(first);
        var shortIds = new ArrayList<String>();
        view.values().forEach(item -> shortIds.addAll(obj(obj(item).get("evidence_ids")).values().stream().map(x -> str(x)).toList()));
        check(!shortIds.isEmpty(), "step projection generates short evidence ids");
        var aliases = first.evidence.aliasesSnapshot();
        check(!aliases.isEmpty(), "alias mapping recorded");
        var byShort = new TreeMap<String, String>();
        aliases.forEach((original, shortId) -> byShort.put(shortId, original));
        String sampleShort = byShort.firstKey();

        var resolved = map("evidence_refs", new ArrayList<>(byShort.keySet()));
        first.evidence.resolve(resolved, new LinkedHashSet<>());
        var event = map("step", steps.get(0).id(), "summary", "已核实 " + sampleShort + " 等字段。",
                "status", "succeeded", "result_status", "completed", "summary_origin", "model_reported",
                "evidence_refs", resolved.get("evidence_refs"), "evidence_ids", resolved.get("evidence_ids"));
        first.skillStepEvents.add(event);

        var checkpoint = new Checkpoint(job.trail, first, Map.of(), Map.of());
        checkpoint.save(null);

        // 断点恢复：新会话从已完成步骤继续，短编号映射必须原样恢复。
        var trail = new AuditTrail(root.resolve("resume"), request);
        trail.parent = job.trail.root;
        var second = new Toolbox(node, request);
        AgentScopeAgent.prepareRequiredData(second, trail);
        var restore = new Checkpoint(trail, second, Map.of(), Map.of());
        check(restore.restore() == null, "partial checkpoint continues");
        check(second.skillStepEvents.size() == 1, "completed step reused");
        check(second.evidence.aliasesSnapshot().equals(aliases), "aliases restored without renumbering");

        // 恢复后继续执行步骤：重新投影仍使用同一短编号，旧编号指向同一原始字段。
        second.evidence.restore(second);
        var resumed = ModelContext.stepTools(second);
        var projected = new HashMap<String, String>();
        resumed.values().forEach(item -> obj(obj(item).get("evidence_ids")).forEach((ref, id) -> projected.put(str(id), str(ref))));
        check(projected.containsKey(sampleShort), "restored short id still visible");
        String originalRef = str(arr(resolved.get("evidence_refs")).get(0));
        check(projected.get(sampleShort).equals(originalRef), "restored short id keeps the same field: " + sampleShort);
        var single = map("evidence_refs", List.of(sampleShort));
        second.evidence.resolve(single, new LinkedHashSet<>());
        check(arr(single.get("evidence_refs")).equals(List.of(originalRef)), "restored short id resolves to the original field");

        // 新出现的字段继续使用后续编号，不复用恢复前的短编号。
        var added = map("evidence_ids", map("synthetic/new/field", "E000000000abc"));
        second.evidence.shorten(added);
        String next = str(obj(added.get("evidence_ids")).get("synthetic/new/field"));
        check(next.matches("E\\d{3,}") && !aliases.containsValue(next) && !next.equals(sampleShort),
                "new evidence continues numbering after restored aliases: " + next);
        System.out.println("PASS short evidence ids restored without renumbering or reuse");
    }
}
