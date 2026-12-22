package com.credit.report;

import com.credit.agent.Skills;
import com.credit.agent.Toolbox;
import java.util.*;
import java.util.regex.*;
import static com.credit.support.Support.*;

/** Per-agent disclosure. Never derive sources from a permission list or from model prose. */
public final class ReportSources {
    private static final Map<String,Object> ALIASES=obj(parse(resource("rules/source-aliases.json")));
    private static final Pattern SECTION=Pattern.compile(
            "(?ms)^#{1,6}\\h+\\**(?:数据来源|资料来源|信息来源|来源说明|免责声明|数据声明)\\**[：:]?\\h*$(.*?)(?=^#{1,6}\\h|^---\\h*$|^\\*\\*(?:分析人|复核人|报告日期|报告结束)\\*\\*|\\z)");
    private static final Pattern FINANCE_FIELD=Pattern.compile("(?m)^\\*\\*数据来源\\*\\*[：:].*$");
    private static final Pattern GAP=Pattern.compile("未(?:提供|查询|取得|获取|调用|接入|核实|收到|上传|能)|无(?:法|相关|可用)|缺少|缺失|不足|待核|待补|需补|建议|拟查询|尚无|不具备|不涉及|未见提供");
    private static final Pattern PLANNED = Pattern.compile(
            "(?:须|需|应|拟|计划|后续|待)(?:进一步)?(?:补充|补齐|接入|查询|调取|核验)|(?:^|[|：:])\\h*接入[^|。；]*进行(?:实时)?查询");
    // Only remove the denied assertion, never whitelist an entire sentence.
    private static final Pattern DENIED_REAL=Pattern.compile(
            "(?:不得|不可|不能|不应|禁止|不代表|并非|并未|未曾|尚未|没有|从未|未)(?:据此|对外)?"
            +"(?:声称|宣称|认为|认定|表明|表示|说明|证明|标注|标记|确认)?[：:「“\\h]*"
            +"(?:已(?:经)?)?(?:查询(?:了)?(?:实时)?权威数据库|(?:均为|全部为|为)真实数据)");
    private static final Pattern CLAIM = Pattern.compile(
            "已(?:经)?(?:接入|查询|取得|获取|调用|核实|调取)|经查|查得|显示|返回|查询结果|来自|取自|引自|来源为|来源[：:]|均为真实数据|全部为真实数据");
    // “上游分析”也是产业链章节标题。仅排除独立标题和明确的产业链用语，其他来源检查仍照常执行。
    private static final Pattern SUPPLY_HEADING = Pattern.compile(
            "(?m)^#{1,6}\\h+(?:[0-9]+(?:\\.[0-9]+)*\\h+)?(?:产业链|供应链)?上游分析\\h*$");
    private static final Pattern SUPPLY_TERM = Pattern.compile("(?:产业链|供应链)上游|上游(?=供应商|原材料|原料|厂商|产业链|议价能力|议价权)");
    private final Map<String,String> endpoints=new LinkedHashMap<>();
    private final Map<String,String> upstream=new LinkedHashMap<>();
    private final Set<String> modes=new LinkedHashSet<>();
    private final boolean user, calculated, mockEnvironment;
    private final Set<String> citedSteps=new HashSet<>();
    private static final Pattern UPSTREAM_REF=Pattern.compile("upstream/[a-z0-9_]+/(?:skill_step:[0-9]+|report_section:[0-9]+|legacy_report)");
    private final List<String> lines=new ArrayList<>();
    private final Set<String> verifiedRefs=new LinkedHashSet<>();

    private final com.credit.data.FinancialFacts financial;
    private final String period;
    private final List<String> failedCore;
    private final Set<String> failedTopics;
    private final ReportAnalysis analysis;
    private final com.credit.guard.BusinessClaims claims;
    public List<String> contentIssues(String report) { return analysis.issues(body(report)); }
    public boolean contradictsRedline(String text) { return ReportAnalysis.contradictsRedline(text); }
    public String supplement(String draft) { return analysis.supplement(body(draft)); }
    public String independentAnalysis() { return analysis.table(); }
    public boolean coreFailed(){ return !failedCore.isEmpty(); }

    public List<String> metricIssues(String markdown) {
        return financial==null ? List.of() : com.credit.guard.MetricConsistency.check(financial,period,body(markdown));
    }

    public ReportSources(Toolbox box) {
        var amounts=arr(obj(box.upstreamInputs.get("financial")).get("verified_amounts"));
        financial=box.hasFinancialData() ? box.facts() :
                box.node.strategy().direct() && !amounts.isEmpty() ? new com.credit.data.FinancialFacts(amounts,box.request.period()) : null;
        period=box.request.period();
        claims=new com.credit.guard.BusinessClaims(box);
        failedCore=box.failedSteps().stream().filter(box.node::core).toList();
        failedTopics=topicKeywords(box.node,failedCore);
        mockEnvironment=!box.provider.real();
        if(box.payload!=null) obj(box.payload.get("source_metadata")).forEach((id,raw)->{
            var meta=obj(raw);
            if(!"available".equals(meta.get("status")))return;
            String label=str(meta.get("label")).strip();
            if(label.isEmpty())label=id;
            String mode=mockEnvironment || Boolean.TRUE.equals(meta.get("is_mock"))?"mock":"real";
            endpoints.put(id,label);
            modes.add(mode);
            lines.add(label+"（"+display(mode)+"）");
        });
        var refs=verifiedRefs;
        for(Object raw:box.skillStepEvents){
            var step=obj(raw);
            if("system_limited".equals(step.get("summary_origin")) || "skipped".equals(step.get("status")))continue;
            for(Object ref:arr(step.get("evidence_refs")))refs.add(str(ref).strip());
        }
        box.upstreamInputs.forEach((key,raw)->{
            var input=obj(raw);
            String prefix="upstream/"+key+"/";
            boolean used=input.containsKey("legacy_report") && refs.contains(prefix+"legacy_report");
            if(used)citedSteps.add(prefix+"legacy_report");
            for(Object item:arr(input.get("steps"))){
                var step=obj(item);
                if(!"system_limited".equals(step.get("summary_origin")) && !"skipped".equals(step.get("status"))
                        && refs.contains(prefix+step.get("step"))){
                    used=true;
                    citedSteps.add(prefix+step.get("step"));
                }
            }
            if(!used)return;
            String mode=str(input.get("data_source"));
            modes.add(mode);
            String label=node(key).label();
            upstream.put(key,label);
            lines.add("上游分析 · "+label+"（"+display(mode)+("limited".equals(input.get("status"))?"，相关结论待核实":"")+"）");
        });
        user=!str(box.request.materials().get("text")).isBlank() && refs.contains("user_materials/text");
        if(user)lines.add("用户提供的调查材料（文本，未经独立核实）");
        // The on-demand writer also receives the computed annual view (ModelContext.business).
        var metrics=box.node.onDemand() && box.hasFinancialData() ? box.facts().calculated() : box.calculated;
        calculated=metrics.values().stream().anyMatch(year->obj(obj(year).get("指标")).values().stream()
                .anyMatch(metric->obj(metric).get("value") instanceof Number));
        analysis=new ReportAnalysis(box,endpoints.keySet());
        if(calculated)lines.add("系统计算的财务指标（依据本次财报科目）");
    }

    public static void checkConfig(){
        ReportAnalysis.checkConfig();
        ALIASES.values().forEach(value->Pattern.compile(str(value)));
    }

    public String mode(){
        if(modes.contains("mixed") || modes.containsAll(List.of("real","mock")))return "mixed";
        if(modes.contains("mock"))return "mock";
        if(modes.size()==1 && modes.contains("real"))return "real";
        return "unknown";
    }

    private static String display(String mode){
        return switch(mode){
            case "mock" -> "模拟数据";
            case "real" -> "业务接口数据";
            case "mixed" -> "含模拟与业务接口数据";
            default -> "来源性质待核实";
        };
    }

    public Map<String,Object> trace(){
        return map("failed_core_steps",failedCore,"verified_refs",verifiedRefs,"endpoints",endpoints,"upstream",upstream,"upstream_steps",new TreeSet<>(citedSteps),"user_text",user,"calculated",calculated,"mode",mode(),"sources",lines);
    }

    public String writerHint(){
        String limits=coreFailed() ? "\n【核心步骤未通过】"+String.join("、",failedCore)
                +(failedTopics.isEmpty()?"":"（涉及主题："+String.join("、",failedTopics)+"）")
                +"。仅排除未通过步骤的判断，逐项分析其余步骤和可独立核对的字段，保留已核实事实和风险警示；仅将依赖未通过步骤的章节结论写为待核实，其余章节的分析结论正常保留，不要整篇写成待核实。综合评级、风险等级、授信决定和建议额度必须写待核实，不得宣称风险已排除。请在对应分析章节说明哪些判断尚无法核实及影响，避免技术术语和内部编号，不得将分析未通过一概归因于客户资料缺失。" : "";
        String observed=independentAnalysis();
        String scope=observed.isEmpty()?"":"\n【可独立核查的事实与分析方向】请在相应章节使用以下事实，明确展示其含义和边界。以关系表表示已知股权、投资及关联路径，不推算未知持股比例。"+observed;
        return limits+scope+"\n【系统核对的来源】"+json(lines)+"。仅可引用清单内来源，缓存和本步历史不是上游报告。"
                +"未取得的资料只可列为缺口或后续建议，明确标注待补充或建议查询，勿与已取得的证据混写。数据来源清单和免责声明由系统追加，不要输出这两节。\n";
    }

    public static String body(String markdown){
        return SECTION.matcher(markdown).replaceAll("").replaceAll("(?m)^\\h*>?\\h*\\*?\\*?免责声明\\*?\\*?[：:].*$","")
                .stripTrailing().replaceFirst("\\s*\\n---$","").stripTrailing();
    }

    public String render(String markdown){
        String text=guardConclusions(body(markdown));
        int chapter=text.indexOf("\n## ");
        if(chapter>0)text=FINANCE_FIELD.matcher(text.substring(0,chapter)).replaceFirst(
                Matcher.quoteReplacement("**数据来源**：见文末数据来源"))+text.substring(chapter);
        String sources=lines.isEmpty()?"- 本次未取得可列示的数据来源。":"- "+String.join("\n- ",lines);
        String notice=switch(mode()){
            case "mock" -> "本报告使用模拟数据，仅供演示。";
            case "mixed" -> "本报告同时使用业务接口数据和模拟数据，仅供演示，不得用于实际授信决策。";
            case "real" -> "本报告依据本次取得的业务资料生成，接口返回不代表已独立核实。";
            default -> (mockEnvironment?"当前为模拟数据环境。":"")+"本次可核实的来源有限，请补充资料后复核。";
        };
        if(!upstream.isEmpty())notice+="上游分析为引用结论，须结合原报告的证据与限制复核。";
        text=text.replaceAll("(?m)^\\|\\h*数据源\\h*\\|[^|]*\\|\\h*$",Matcher.quoteReplacement("| 数据源 | 见文末数据来源 |"));
        return text+"\n\n## 数据来源\n\n"+sources+"\n\n## 免责声明\n\n"+notice
                +"数据来源、报告期及审计状态以报告披露为准。未取得的资料不代表风险已排除。"
                +"本报告仅供调查参考，不构成投资建议或授信审批决定，使用前须人工复核。\n";
    }

    /** Keep the original audit event intact. Apply the same isolation to text and downstream handoff. */
    public Map<String,Object> limitedStep(Map<String,Object> event, Set<String> errors) {
        var safe = new LinkedHashMap<>(event);
        var paragraphs = new ArrayList<String>();
        if ("system_limited".equals(event.get("summary_origin")) || "skipped".equals(event.get("status")))
            paragraphs.add("本步骤未取得可用结论，须人工复核。");
        else
            for (String part : redact(str(event.get("summary"))).split("\\R\\s*\\R"))
                paragraphs.add(isolate(part,errors));
        safe.put("summary",String.join("\n\n",paragraphs));
        for (String key : List.of("missing_sources","risk_signals"))
            if (event.containsKey(key)) safe.put(key,arr(event.get(key)).stream()
                    .map(item -> isolate(redact(str(item)),errors)).toList());
        return safe;
    }

    private static final Pattern RATING=Pattern.compile(
            "((?:综合|总体|整体|最终|企业)?(?:风险等级|预警等级|风险评级|信用评级|授信评级|综合评级|财务健康评级|授信建议评级|风险评估结果|建议额度|建议授信额度|授信决定|综合风险|综合风险评定))"
            +"\\h*(?:为|是|建议为|评为|评估为|判定为|[：:]|\\h*\\|)\\h*[^|\\n]+");
    private static final Pattern DECISION=Pattern.compile(
            "(?:综合|总体|整体|最终|企业|客户)(?:信用)?风险(?:为|属于|评为|判定为|较|处于|水平)?(?:极高|较高|较低|中等|高|中|低|可控)"
            +"|(?:评定为|判定为|属于|评为|风险等级为|结论[：:])\\h*(?:高|中|低|无)风险"
            +"|(?:建议|同意|批准)(?:有条件|予以|通过|批准|给予|提供)?授信(?:额度)?[\\d,.，万元亿]*"
            +"|(?:风险|异常|欺诈)已排除|(?:综合|整体|总体)?(?:无风险|低风险|中风险|高风险)(?:企业|客户|等级)"
            +"|(?:已排除|确认无|不存在|未发现)(?:重大|任何|相关)?(?:风险|异常|欺诈|关联交易风险)");
    private static final Pattern GLOBAL_VERDICT=Pattern.compile(
            "(?:综合|总体|整体|最终|企业|客户)\\h*(?:信用)?(?:风险等级|风险评级|信用评级|授信评级|综合评级|综合风险|风险评估结果|风险评定)"
            +"|风险等级\\h*(?:为|是|：|:)"
            +"|(?:建议|同意|批准)(?:有条件|予以|通过|批准|给予|提供)?授信"
            +"|建议(?:授信)?额度|授信决定|授信建议"
            +"|(?:风险|异常|欺诈)已排除|(?:确认|已)排除(?:重大|任何|相关)?(?:风险|异常|欺诈)"
            +"|(?:综合|整体|总体)?(?:无风险|低风险|中风险|高风险)(?:企业|客户|等级)"
            +"|综合(?:评级|结论|判断)");
    private static final Pattern SECTION_HEADING=Pattern.compile("^\\h*#{1,6}\\h+.*$");
    private static final String PENDING="待核实";

    /** 核心步骤失败只影响相关章节：章节标题与失败步骤主题匹配，或属于综合结论/授信决策章节。 */
    private static boolean dependentSection(String heading, Set<String> topics) {
        if (heading.isBlank()) return true;
        if (has("综合|总体|整体|最终|结论|总评|总结|授信|决策|核心判断|风险提示|处置建议|审批|红线", heading)) return true;
        for (String topic:topics) if (heading.contains(topic)) return true;
        return false;
    }

    /** 整体评级/授信决策依赖全部核心步骤，无论出现在哪个章节都必须待核实。 */
    private static boolean isOverallLabel(String label) {
        String value=label.replace("**","").replace("__","").strip();
        return value.matches("(?:综合|总体|整体|最终|企业|客户)?(?:风险等级|预警等级|风险评级|信用评级|授信评级|综合评级|授信建议评级|风险评估结果|建议额度|建议授信额度|授信决定|综合风险|综合风险评定)")
                || value.matches("(?:综合|总体|整体|最终)(?:评级|评分|结论|风险).*");
    }

    /** 从失败的核心步骤标题提取主题词，用于判断报告章节是否依赖该步骤。 */
    private static Set<String> topicKeywords(Node node, List<String> failed) {
        if (failed.isEmpty()) return Set.of();
        var labels=new HashMap<String,String>();
        try {
            var checks=Skills.phaseChecks(node);
            for (var step:Skills.steps(node)) {
                var label=new StringJoiner("、").add(step.label());
                for(var item:Skills.checklist(node))
                    if(arr(checks.get(step.id())).contains(item.id())) label.add(item.label());
                labels.put(step.id(),label.toString());
            }
        } catch (RuntimeException ignored) {
            // 步骤标题缺失时退回到整篇保守处理。
        }
        var topics=new LinkedHashSet<String>();
        for (String id:failed) {
            String label=labels.getOrDefault(id,"").replaceFirst("^(?:步骤|阶段)\\s*\\d+\\s*[：:]\\s*","").strip();
            for (String part:label.split("[、，,与和及/（）()：:\\s]+")) {
                String topic=part.replaceAll("(?:分析|评估|识别|判断|核查|核验|计算|汇总|生成|输出|整理|梳理|总结|报告|结果|结论)$","").strip();
                if (topic.length()>=2) topics.add(topic);
                if (part.length()>=2) topics.add(part);
            }
        }
        return topics;
    }

    /** Keep observations and red-line warnings. Do not publish a definitive verdict without core checks. */
    public String guardConclusions(String text) {
        if (!coreFailed()) return text;
        var topics=failedTopics;
        // 无法识别失败步骤主题时保守处理整篇报告，避免遗漏依赖失败步骤的结论。
        boolean unknownTopic=topics.isEmpty();
        var out=new ArrayList<String>();
        var ratingColumns=new HashSet<Integer>();
        String[] lines=text.split("\\n",-1);
        String heading="";
        for (int n=0;n<lines.length;n++) {
            String line=lines[n];
            String plain=line.replace("**","").replace("__","");
            if (SECTION_HEADING.matcher(plain).matches()) {
                heading=plain.strip();
                ratingColumns.clear();
                out.add(line);
                continue;
            }
            boolean dependent=unknownTopic || dependentSection(heading,topics);
            if (plain.stripLeading().startsWith("|")) {
                var cells=new ArrayList<>(Reports.cells(plain));
                boolean header=n+1<lines.length && lines[n+1].matches("\\h*\\|[\\h:|\\-]+");
                if (header) {
                    ratingColumns.clear();
                    for (int i=0;i<cells.size();i++)
                        if (RATING.matcher(cells.get(i)+"|值").matches()
                                && (dependent || isOverallLabel(cells.get(i)))) ratingColumns.add(i);
                    out.add(line);
                    continue;
                }
                if (plain.matches("\\h*\\|[\\h:|\\-]+")) { out.add(line); continue; }
                boolean changed=false;
                for (int i=0;i<cells.size();i++) {
                    String cell=cells.get(i);
                    boolean label=RATING.matcher(cell+"|值").matches();
                    if (i+1<cells.size() && label && (dependent || isOverallLabel(cell))) {
                        cells.set(++i,PENDING);
                        changed=true;
                    } else if (ratingColumns.contains(i)
                            || (dependent && (RATING.matcher(cell).find() || DECISION.matcher(cell).find()))
                            || (!dependent && GLOBAL_VERDICT.matcher(cell).find())) {
                        cells.set(i,PENDING);
                        changed=true;
                    }
                }
                out.add(changed?"| "+String.join(" | ",cells)+" |":line);
            } else {
                ratingColumns.clear();
                if (!RATING.matcher(plain).find() && !DECISION.matcher(plain).find() && !GLOBAL_VERDICT.matcher(plain).find()) {
                    out.add(line);
                    continue;
                }
                StringBuilder safe=new StringBuilder();
                for (String sentence:plain.split("(?<=[。；])|(?<=，)(?![0-9])")) {
                    var label=RATING.matcher(sentence);
                    if (label.find()) {
                        String name=label.group(1);
                        if (dependent || isOverallLabel(name))
                            safe.append(sentence,0,label.start()).append(name).append("：").append(PENDING).append("。");
                        else safe.append(sentence);
                    } else if (dependent && DECISION.matcher(sentence).find())
                        safe.append(PENDING).append("。");
                    else if (GLOBAL_VERDICT.matcher(sentence).find())
                        safe.append(PENDING).append("。");
                    else safe.append(sentence);
                }
                out.add(safe.toString());
            }
        }
        return String.join("\n",out);
    }

    private String isolate(String part,Set<String> errors) {
        var issues = new ArrayList<>(violations(part));
        issues.addAll(metricIssues(part));
        if (issues.isEmpty()) return guardConclusions(part);
        errors.addAll(issues);
        return "本段来源或指标存在冲突，已隔离，须人工复核。";
    }

    /** Check affirmative attributions only. Requests for more material are not evidence claims. */
    public List<String> violations(String markdown){
        var errors=new LinkedHashSet<String>();
        errors.addAll(claims.issues(body(markdown)));
        String content = SUPPLY_HEADING.matcher(body(markdown)).replaceAll("");
        for(String part:content.split("[。；;，,\\n]|但(?:是)?|然而|却")){
            String clause=DENIED_REAL.matcher(part.replace("**","")).replaceAll("");
            boolean claim = CLAIM.matcher(clause).find();
            if(!claim && (GAP.matcher(clause).find() || PLANNED.matcher(clause).find()))continue;
            var upstreamRef=UPSTREAM_REF.matcher(clause);
            while(upstreamRef.find()) if(!citedSteps.contains(upstreamRef.group()))
                errors.add("引用了未经确认的上游步骤："+upstreamRef.group());
            if(has("upstream/skill_step|上游/skill_step|上游/query_|上游分析步骤",clause))
                errors.add("不得把当前智能体的步骤或工具当作上游分析");
            boolean attribution=claim || has("真实数据|权威数据库|数据源|来源|来自|依据|根据|基于|显示|查询了|已查|已获取|已取得|已调用|提供的|引自|引用|查得|返回|经查|调取|取自|获取自|已核实|模拟数据",clause);
            String attributionText = SUPPLY_TERM.matcher(clause).replaceAll("产业链");
            if(has("upstream/|上游[/／]|上游.*(?:报告|分析|结论|结果|步骤)",attributionText)){
                if(upstream.isEmpty())errors.add("本次未引用上游报告，不能将接口或本智能体步骤称为上游分析");
                else for(Node n:NODES) if(!upstream.containsKey(n.key()) &&
                        (clause.contains(n.label()) || clause.contains("upstream/"+n.key()+"/")
                                || n.strategy().financial() && has("上游财务|上游财报",clause)))
                    errors.add("未引用该上游报告："+n.label());
            }
            if(!attribution)continue;
            if(has("均为模拟数据|全部为模拟数据",clause) && mode().equals("mixed"))
                errors.add("混合来源不能整体标为模拟数据");
            ALIASES.forEach((endpoint,regex)->{
                if(!endpoints.containsKey(endpoint) && has(str(regex),clause))errors.add("正文引用了未取得的接口："+endpoint);
            });
            if(!user && has("用户上传|用户提供的材料|用户提供的文件",clause))errors.add("未引用用户材料，不得称其为数据来源");
            if(!mode().equals("real") && has("均为真实数据|全部为真实数据|已(?:经)?查询(?:了)?实时权威数据库",clause))
                errors.add("不能将未核实或模拟数据标记为真实数据");
            if(mode().equals("real") && has("均为模拟数据|全部为模拟数据",clause))errors.add("业务接口数据不能整体标为模拟数据");
        }
        return List.copyOf(errors);
    }
}
