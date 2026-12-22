package com.credit.agent;

import com.credit.data.BusinessFacts;
import java.util.*;
import java.util.regex.Pattern;
import static com.credit.support.Support.*;

/** Only index fields in the actual projection. IDs stay stable across retries and restores. */
final class EvidenceIndex {
    private record Entry(String ref, Map<String,Object> fact, boolean financial) {}
    private final Map<String,Entry> entries = new HashMap<>();

    // Aliases are local to one Toolbox. A new snapshot never reuses a previous short number.
    private final Map<String,String> shortIds=new LinkedHashMap<>(), originals=new HashMap<>();
    private int nextId=0;

    private String alias(String id) {
        return shortIds.computeIfAbsent(id,key->{
            String name=String.format(Locale.ROOT,"E%03d",++nextId);
            originals.put(name,key);
            return name;
        });
    }

    /** 断点恢复时保存短编号映射，确保恢复后 E001 仍指向原来的字段。 */
    synchronized Map<String,String> aliasesSnapshot() {
        return new LinkedHashMap<>(shortIds);
    }

    /** 恢复已分配的短编号，后续新编号从现有最大编号继续递增，不复用旧编号。 */
    synchronized void restoreAliases(Map<String,Object> snapshot) {
        shortIds.clear();
        originals.clear();
        nextId=0;
        if (snapshot==null || snapshot.isEmpty()) return;
        var entries=new ArrayList<Map.Entry<String,String>>();
        snapshot.forEach((original,alias)->{
            String value=str(alias).strip();
            if (value.matches("E\\d{3,9}")) entries.add(Map.entry(str(original),value));
        });
        entries.sort(Comparator.comparing(Map.Entry::getValue));
        for (var entry:entries) {
            if (originals.containsKey(entry.getValue())) continue;
            shortIds.put(entry.getKey(),entry.getValue());
            originals.put(entry.getValue(),entry.getKey());
            nextId=Math.max(nextId,Integer.parseInt(entry.getValue().substring(1)));
        }
    }

    synchronized void shorten(Map<String,Object> view) {
        var ids=obj(view.get("evidence_ids"));
        if (ids.isEmpty()) return;
        var wire=map();
        ids.forEach((ref,id)->wire.put(ref,alias(str(id))));
        view.put("evidence_ids",wire);
    }

    synchronized List<String> historyIds(List<Object> ids) {
        return ids.stream().map(x->str(x)).filter(id->lookup(id)!=null).map(this::alias).toList();
    }

    synchronized List<String> allowed(Toolbox box) {
        var allowed=new ArrayList<String>();
        shortIds.forEach((id,name)->{ if (lookup(id)!=null) allowed.add(name); });
        allowed.addAll(aliases.keySet());
        if (!str(box.request.materials().get("text")).isBlank()) allowed.add("user_materials/text");
        return List.copyOf(allowed);
    }

    private final Set<String> upstream = new TreeSet<>();
    private final Map<String,String> aliases=new LinkedHashMap<>();

    String upstreamHint() {
        return aliases.isEmpty() ? "" : "上游仅供参考，保留受限标记和缺口。evidence_refs 仅用实际提供的 U 编号引用直接上游，禁止自行拼接路径。";
    }

    Map<String,String> upstreamIds() { return Collections.unmodifiableMap(aliases); }


    void registerUpstream(Map<String,Object> inputs) {
        upstream.clear();
        aliases.clear();
        inputs.forEach((key,value) -> {
            String prefix = "upstream/"+key+"/";
            var input = obj(value);
            if (input.containsKey("legacy_report")) upstream.add(prefix+"legacy_report");
            for (var raw : arr(input.get("steps"))) {
                var step = obj(raw);
                if (!"system_limited".equals(step.get("summary_origin")) && !"skipped".equals(step.get("status")))
                    upstream.add(prefix+step.get("step"));
            }
        });
        for (String path:upstream) aliases.put(String.format(Locale.ROOT,"U%03d",aliases.size()+1),path);
    }

    // Lifetime is one Toolbox execution. Only accepted references survive a projection change.
    private record Verified(Entry entry,String tool,String version) {}
    private final Map<String,Verified> history = new HashMap<>();
    private final Map<String,Entry> reusable = new HashMap<>();

    private String version(Toolbox box,String tool) {
        if (!box.availableTools().contains(tool) || !box.preparedData.containsKey(tool)) return "";
        var source = new LinkedHashMap<>(obj(box.preparedData.get(tool)));
        source.remove("query_trace");
        return sha(json(source));
    }

    synchronized void begin(Toolbox box) {
        entries.clear();
        reusable.clear();
        var versions = new HashMap<String,String>();
        history.forEach((id,verified) -> {
            String current = versions.computeIfAbsent(verified.tool(),t -> version(box,t));
            if (current.equals(verified.version())) reusable.put(id,verified.entry());
        });
    }

    synchronized void remember(Toolbox box,Map<String,Object> event) {
        if (!"model_reported".equals(event.get("summary_origin"))
                || !Set.of("succeeded","limited").contains(event.get("status"))) return;
        var versions = new HashMap<String,String>();
        for (Object raw : arr(event.get("evidence_ids"))) {
            String id = str(raw);
            var entry = entries.get(id);
            if (entry == null || !arr(event.get("evidence_refs")).contains(entry.ref())) continue;
            String tool = entry.financial() ? "query_financial_data" : entry.ref().split("/",2)[0];
            String fingerprint = versions.computeIfAbsent(tool,t -> version(box,t));
            if (!fingerprint.isEmpty()) history.put(id,new Verified(entry,tool,fingerprint));
        }
    }

    // Checkpoint has already reloaded and compared the sources. Rebuild only accepted ID/path pairs.
    synchronized void restore(Toolbox box) {
        history.clear();
        entries.clear();
        reusable.clear();
        if (box.skillStepEvents.isEmpty()) return;
        box.preparedData.forEach((tool,data) -> annotate(box,tool,ModelContext.business(box,obj(data),true)));
        for (var event : box.skillStepEvents) remember(box,obj(event));
        entries.clear();
    }

    private Entry lookup(String id) {
        return entries.getOrDefault(id,reusable.get(id));
    }

    synchronized void retainVisible(Map<String,Object> view) {
        var visible = new HashSet<Object>();
        view.values().forEach(data -> visible.addAll(obj(obj(data).get("evidence_ids")).values()));
        entries.keySet().retainAll(visible);
    }

    private void add(Toolbox box, Map<String,Object> ids, String ref, Map<String,Object> fact, boolean financial) {
        String id = "E" + sha(json(List.of(box.node.key(),ref,fact))).substring(0,12);
        var entry = new Entry(ref,fact,financial);
        var previous = entries.putIfAbsent(id,entry);
        if (previous != null && !previous.equals(entry)) throw new IllegalStateException("证据编号冲突");
        ids.put(ref,id);
    }

    synchronized void annotate(Toolbox box, String tool, Map<String,Object> view) {
        if (view.containsKey("projection")) return;
        var ids = map();
        if (tool.equals("query_financial_data") && box.hasFinancialData()) {
            var records = obj(obj(view.get("materials")).get("financial_records"));
            obj(records.get("年度")).forEach((year,data) -> obj(obj(data).get("科目")).keySet()
                    .forEach(code -> annual(box,ids,year,code)));
            for (var row : arr(view.get("raw_fields"))) {
                annual(box,ids,str(obj(row).get("report_period")),str(obj(row).get("field_code")));
            }
        } else if (tool.startsWith("query_")) {
            var source = obj(box.preparedData.get(tool));
            for (String endpoint : obj(source.get("source_metadata")).keySet()) {
                if (!BusinessFacts.GROUPS.containsKey(endpoint)) continue;
                var fields = BusinessFacts.fields(source,endpoint);
                var shown = view.containsKey("selected_fields") ? obj(view.get("selected_fields"))
                        : BusinessFacts.fields(view,endpoint);
                for (String key : shown.keySet()) {
                    if (!Set.of("available","zero").contains(BusinessFacts.status(fields,key))) continue;
                    var value = fields.get(key);
                    var fact = value instanceof List || value instanceof Map ? map()
                            : map("tool",tool,"field",key,"value",str(value));
                    add(box,ids,tool+"/"+key,fact,false);
                }
            }
        } else if (box.node.strategy().related() && box.preparedData.containsKey(tool)) {
            for (String key : view.keySet()) {
                if (!Set.of("status","query_trace","source_metadata").contains(key)
                        && Set.of("available","zero").contains(BusinessFacts.status(view,key)))
                    add(box,ids,tool+"/"+key,map(),false);
            }
        }
        if (!ids.isEmpty()) view.put("evidence_ids",ids);
    }

    private void annual(Toolbox box, Map<String,Object> ids,String year,String code) {
        var amount = box.facts().amount(year,code);
        if (amount != null) add(box,ids,year+"/"+code,map("year",year,"code",code,"amount",amount),true);
    }

    private static final Pattern ID = Pattern.compile("E[0-9a-f]{12}");
    private static final Pattern OTHER_SOURCE = Pattern.compile("(?i)E[0-9a-f]{12}|upstream/|user_materials/");
    private static final Pattern ANNOTATION = Pattern.compile("([^()（）]+?)\\s*(?:（([^（）]+)）|\\(([^()]+)\\))");

    // 仅接受 编号（说明）或 原始路径（编号）。说明本身不作为证据，也不能替代事实校验。
    private String canonical(String ref, Set<String> adjustments) {
        var parts = ANNOTATION.matcher(ref);
        if (!parts.matches()) return ref;
        String left = parts.group(1).strip();
        String right = (parts.group(2)!=null ? parts.group(2) : parts.group(3)).strip();
        String id;
        if (ID.matcher(left).matches()) {
            if (OTHER_SOURCE.matcher(right).find())
                throw new SkillExecution.FactMismatch("evidence_refs 每项仅允许一个证据编号，不要附加其他来源");
            id = left;
            if (right.matches("(?i)(?:query_|get_|[0-9]{4}/).*") && lookup(id)!=null
                    && !lookup(id).ref().equals(right))
                throw new SkillExecution.FactMismatch("证据编号与附带路径不一致，请核对后单独引用编号");
        } else if (ID.matcher(right).matches()) {
            id = right;
            if (lookup(id)!=null && !lookup(id).ref().equals(left))
                throw new SkillExecution.FactMismatch("证据路径与编号不一致，请核对后单独引用编号");
        } else return ref;
        adjustments.add("evidence_id_normalized");
        return id;
    }

    synchronized Map<String,Object> correctionIds(Map<String,Object> field) {
        String required = field.isEmpty() ? "" : field.get("year")+"/"+field.get("code");
        var ids=map();
        entries.forEach((id,entry) -> {
            if (entry.ref().equals(required) || required.isEmpty() && ids.size()<40) ids.put(entry.ref(),alias(id));
        });
        return ids;
    }

    // 仅解析完整的短编号序列或独立编号的纯文字注释，不处理路径、长编号或未知后缀。
    static List<Object> splitRefs(List<Object> input,Set<String> adjustments) {
        var out=new ArrayList<Object>();
        for (Object raw:input) {
            String s=str(raw).strip();
            var annotated=Pattern.compile("^([EU][0-9]{3,9})(?:（[\\p{IsHan}A-Za-z ]{1,40}）|\\([\\p{IsHan}A-Za-z ]{1,40}\\))$").matcher(s);
            if (annotated.matches()) {
                out.add(annotated.group(1));
                adjustments.add("reference_note_removed");
            } else if (s.matches("[EU][0-9]{3,9}(?:[、,，;；\\s]*[EU][0-9]{3,9})+")
                    && !s.matches("E[0-9a-fA-F]{12}")) {
                var ids=Pattern.compile("[EU][0-9]{3,9}").matcher(s);
                while (ids.find()) out.add(ids.group());
                adjustments.add("reference_sequence_split");
            } else out.add(raw);
        }
        return out;
    }

    synchronized void resolve(Map<String,Object> result, Set<String> adjustments) {
        var refs = new LinkedHashSet<String>();
        var used = new ArrayList<String>();
        var business = new ArrayList<>(arr(result.get("business_facts")));
        var financial = new ArrayList<>(arr(result.get("financial_facts")));
        for (Object raw : arr(result.get("evidence_refs"))) {
            String input=str(raw).strip();
            if (input.matches("E[0-9]{3,9}")) {
                String original=originals.get(input);
                if (original==null || lookup(original)==null)
                    throw new SkillExecution.FactMismatch("无效或不可见的证据编号 "+input+"，请仅选择本步已取得的字段");
                input=original;
                adjustments.add("local_id_resolved");
            } else if (input.matches("(?is).*\\bE\\d{3,9}(?![a-f0-9]).*")) {
                throw new SkillExecution.FactMismatch("证据编号必须单独成项，不附带摘要或说明");
            }
            String id = canonical(input,adjustments);
            if (id.matches("(?is).*\\bU[0-9]+.*")) {
                if (!aliases.containsKey(id)) throw new SkillExecution.FactMismatch("未提供的上游编号 "+id);
                id=aliases.get(id);
                adjustments.add("upstream_id_resolved");
            }
            if (id.matches("upstream/[a-z0-9_]+/step:[0-9]+")) {
                String normalized = id.replace("/step:", "/skill_step:");
                if (upstream.contains(normalized)) {
                    id = normalized;
                    adjustments.add("upstream_ref_normalized");
                }
            }
            if (id.toLowerCase(Locale.ROOT).contains("upstream/") && !upstream.contains(id))
                throw new SkillExecution.FactMismatch("未提供的上游步骤 "+id+
                        (upstream.isEmpty() ? "，本轮无可引用的上游步骤" : "，请使用本轮提供的 U 编号"));
            if (!id.matches("(?i)E[0-9a-f]+")) {
                if (id.matches("(?i).*E[0-9a-f]{12}.*") || id.matches("E[0-9].*") || id.matches("E[A-Za-z0-9_-]{12}"))
                    throw new SkillExecution.FactMismatch("evidence_refs 请逐项填写本轮 evidence_ids 中的单个有效编号，不要拼接多个编号或说明");
                refs.add(id);
                continue;
            }
            var entry = lookup(id);
            if (entry == null) throw new SkillExecution.FactMismatch("未知或未提供的证据编号 "+id);
            if (used.contains(id)) continue;
            if (!entries.containsKey(id)) adjustments.add("historical_evidence_reused");
            refs.add(entry.ref());
            used.add(id);
            if (!entry.fact().isEmpty()) (entry.financial() ? financial : business).add(entry.fact());
        }
        if (refs.size()<arr(result.get("evidence_refs")).size()) adjustments.add("evidence_refs_deduplicated");
        result.put("evidence_refs",List.copyOf(refs));
        if (!used.isEmpty()) {
            result.put("evidence_ids",used);
            result.put("business_facts",business);
            result.put("financial_facts",financial);
        }
    }
}
