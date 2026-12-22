package com.credit.agent;
import com.credit.support.Support;
import com.credit.support.AuditTrail;
import static com.credit.support.Support.*;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;

/** One atomic checkpoint per agent. Re-query sources and compare before replaying any conclusions. */
public final class Checkpoint {
    private final AuditTrail trail;
    private final Toolbox box;
    private final String signature;
    private final Path path;
    private int reusable;

    public Checkpoint(AuditTrail trail, Toolbox box, Map<String,String> upstream, Map<String,String> env) throws IOException {
        this.trail = trail;
        this.box = box;
        var node = box.node;
        path = trail.root.resolve("checkpoints").resolve(node.key()+".json");
        String config = env.getOrDefault("DATA_PROVIDER_CONFIG","").strip();
        var resources = new TreeMap<String,String>();
        for (String group : List.of("assets","references"))
            for (String file : resourceFiles("skills/"+node.skill()+"/"+group))
                resources.put(file,sha(resource(file)));
        for (String file : List.of("rules/report-quality.json","rules/analysis-phases.json","rules/step-validation.json","rules/report-validation.json","rules/evidence-guard.json","rules/source-aliases.json","rules/risk-library.json","skill-context.json","rules/contracts.json","financial-field-catalog.json",
                "indicator-specs.json","validator-specs.json","quality.json","business-mapping.json"))
            resources.put(file,sha(resource(file)));
        resources.put("workflow.json",sha(com.credit.pipeline.Workflow.readConfig()));
        signature = sha(json(map("version",7,"node",node.key(),"request",box.request.context(),
                "materials",box.request.materials(),"params",box.request.interfaceParams(),
                "upstream",new TreeMap<>(upstream),"skill",Skills.text(node),"resources",resources,
                "real",box.provider.real(),"config",sha(config.isEmpty()?resource("data-provider.internal.json"):Files.readString(Path.of(config))),
                "native_steps",env.getOrDefault("LLM_NATIVE_STEPS","false"),"model",box.model,"base",env.get("LLM_BASE_URL"))));
    }

    private String sources() {
        var data = new TreeMap<String,Object>();
        box.preparedData.forEach((k,v) -> {
            var copy = new LinkedHashMap<>(obj(v));
            copy.remove("query_trace");
            data.put(k,copy);
        });
        return sha(json(data));
    }

    public void save(String report) throws IOException {
        if (box.hasStepFailure() || !box.requiredToolFailures.isEmpty() || box.degraded || Thread.currentThread().isInterrupted()) return;
        var body = map("signature",signature,"sources",sources(),"tools",List.copyOf(box.preparedData.keySet()),
                "steps",box.skillStepEvents,"report",report,"evidence_aliases",box.evidence.aliasesSnapshot());
        String payload = json(body);
        Files.createDirectories(path.getParent());
        var temp = Files.createTempFile(path.getParent(),".save-",".tmp");
        try {
            Files.writeString(temp,json(map("sha256",sha(payload),"payload",payload)));
            try { Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    public String restore() throws Exception {
        if (trail.parent == null || !box.requiredToolFailures.isEmpty()) return null;
        var file = trail.parent.resolve("checkpoints").resolve(path.getFileName());
        if (!Files.isRegularFile(file) || !file.toRealPath().startsWith(trail.parent.toRealPath())) return null;
        Map<String,Object> state;
        try {
            var envelope = obj(parse(Files.readString(file)));
            var payload = str(envelope.get("payload"));
            if (!sha(payload).equals(envelope.get("sha256"))) return null;
            state = obj(parse(payload));
        } catch (RuntimeException | IOException invalid) { return null; }
        if (!signature.equals(state.get("signature"))) return null;
        boolean selected = box.node.key().equals(trail.retryAgent);
        if (selected && trail.retryStep.isEmpty()) return null;
        if (Skills.onDemand(box.node.key())) {
            try {
                box.activeStep = "data";
                for (Object name : arr(state.get("tools"))) {
                    String tool = str(name);
                    if (!box.availableTools().contains(tool)) return null;
                    if (!box.preparedData.containsKey(tool))
                        AgentScopeAgent.executeTool(box,trail,tool,map(),"data","checkpoint_verify");
                }
            } finally { box.activeStep = null; }
        }
        if (!sources().equals(state.get("sources"))) {
            trail.emit(box.node.key(),"checkpoint","skipped","接口快照已变化，重新分析");
            return null;
        }
        var steps = Skills.steps(box.node);
        var events = arr(state.get("steps"));
        if (events.size()>steps.size()) return null;
        String report = str(state.get("report"));
        boolean complete = !selected && !report.isBlank() && events.size()==steps.size();
        // 预加载节点仍按完整报告恢复；步骤会话彼此独立。
        if (!complete && !Skills.onDemand(box.node.key())) return null;
        box.evidence.restoreAliases(state.get("evidence_aliases") instanceof Map<?,?> aliases
                ? obj(aliases) : map());
        for (int i=0;i<events.size();i++) {
            var step = steps.get(i);
            if (step.id().equals(trail.retryStep) && selected) break;
            var event = new LinkedHashMap<>(obj(events.get(i)));
            if (!step.id().equals(event.get("step")) || "system_limited".equals(event.get("summary_origin"))) break;
            var artifact = trail.root.resolve("diagnostics").resolve(box.node.key()).resolve(step.id().replace(':','_')+".result.json");
            event.put("artifact_ref",artifact.toString());
            event.put("duration",0);
            write(artifact,json(event));
            box.skillStepEvents.add(event);
            reusable++;
            trail.emit(box.node.key(),step.id(),str(event.get("status")),step.label()+"（复用）",
                    "summary",event.get("summary"),"artifact_ref",artifact.toString(),"reused",true,
                    "validation_level",event.get("validation_level"),"core_step",event.get("core_step"),
                    "adjustments",event.get("adjustments"),"warnings",event.get("warnings"),
                    "summary_origin",event.get("summary_origin"),"evidence_refs",event.get("evidence_refs"),
                    "missing_sources",event.get("missing_sources"),"unavailable_refs",event.get("unavailable_refs"));
        }
        complete &= reusable==steps.size();
        if (reusable>0) {
            save(complete ? report : null);
            trail.emit(box.node.key(),"checkpoint","succeeded",complete?"复用已校验报告":"从已完成步骤继续",
                    "source_job",trail.parent.getFileName().toString(),"steps",reusable);
        }
        return complete ? report : null;
    }
}
