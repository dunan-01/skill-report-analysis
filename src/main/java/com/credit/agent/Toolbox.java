package com.credit.agent;
import com.credit.support.Support;
import com.credit.data.DataProvider;
import com.credit.data.BusinessFacts;
import com.credit.data.FinancialFacts;
import com.credit.data.Indicators;
import static com.credit.support.Support.arr;
import static com.credit.support.Support.map;
import static com.credit.support.Support.obj;
import static com.credit.support.Support.parse;
import static com.credit.support.Support.resource;
import static com.credit.support.Support.str;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class Toolbox {

    public final DataProvider provider;
    public final Support.Node node;
    public final Support.Request request;
    public Map<String, Object> payload;
    public final Map<String, Object> company;
    public final List<Object> rows;
    public Map<String, Object> calculated = map();
    public final List<Object> audit = new ArrayList<>();
    public final List<Object> validations = new ArrayList<>();
    public final List<Object> skillStepEvents = new ArrayList<>();
    public final Set<String> successfulTools = new java.util.LinkedHashSet<>();
    public Map<String,Object> upstreamInputs = Map.of();
    public final Map<String, Object> preparedData = map();
    public final Set<String> requiredToolsAttempted = new java.util.LinkedHashSet<>();
    public final Map<String,Object> requiredToolFailures = map();
    private FinancialFacts facts;
    final EvidenceIndex evidence = new EvidenceIndex();
    public Checkpoint checkpoint;
    public boolean degraded;
    public List<String> failedSteps() {
        return skillStepEvents.stream().map(item -> obj(item))
                .filter(step -> "system_limited".equals(step.get("summary_origin")))
                .map(step -> str(step.get("step"))).toList();
    }
    public boolean hasStepFailure() { return !failedSteps().isEmpty(); }
    public String activeStep;
    SkillContextPlan stepPlan;
    final Set<String> suppliedTools = new java.util.HashSet<>();

    public FinancialFacts facts() {
        if (facts == null) {
            var records = rows != null ? rows : arr(obj(obj(preparedData.get("query_financial_data")).get("materials")).get("financial_records"));
            facts = new FinancialFacts(records,request.period());
        }
        return facts;
    }

    public boolean hasFinancialData() {
        return rows != null || preparedData.containsKey("query_financial_data");
    }

    public String model;

    public Toolbox(Support.Node node, Support.Request request) {
        this(node, request, DataProvider.configured(Map.of()));
    }

    public Toolbox(Support.Node node, Support.Request request, DataProvider provider) {
        // prefetch 技能在构造时即通过 provider 取回并组包接口数据；on_demand 技能由模型按需调用工具取数。
        this(node, request, !Skills.onDemand(node.key()) ? provider.load(node.key(), request) : null, provider);
    }

    public Toolbox(Support.Node node, Support.Request request, Map<String, Object> initialPayload) {
        this(node, request, initialPayload, DataProvider.configured(Map.of()));
    }

    private Toolbox(Support.Node node, Support.Request request, Map<String, Object> initialPayload, DataProvider provider) {
        this.provider = provider;
        this.node = node;
        this.request = request;
        this.payload = initialPayload;
        this.company = this.payload != null ? obj(this.payload.get("company")) : null;
        this.rows = node.strategy().financial() ? arr(this.payload.get("records")) : null;
    }

    public List<String> availableTools() {
        return provider.tools(node.key());
    }
    public List<String> currentTools() {
        return Skills.onDemand(node.key()) && activeStep == null ? List.of() : availableTools();
    }
    public void requirePreparedData() {
        if (Skills.onDemand(node.key())) return;
        var missing = availableTools().stream().filter(t -> !successfulTools.contains(t)).toList();
        if (!missing.isEmpty()) throw new IllegalStateException("数据准备未完成，禁止启动分析或生成报告：" + String.join("、", missing));
    }

    public Map<String, Object> call(String name, Map<String, Object> args) {
        return call(name,args,new java.util.LinkedHashSet<>());
    }

    Map<String,Object> call(String name, Map<String,Object> args, Set<String> changes) {
        if (!availableTools().contains(name)) {
            throw new IllegalArgumentException("未知工具: " + name);
        }

        if (Skills.onDemand(node.key())) {
            if (activeStep == null)
                throw new IllegalArgumentException("仅调查步骤中可以调用查询工具："+name);
            boolean finance = name.equals("query_financial_data");
            var query = QueryArguments.parse(args,finance,request.period(),provider.fieldNames(name));
            changes.addAll(query.changes());
            String year = query.year();
            var codes = query.codes();
            Map<String,Object> result;
            if (preparedData.containsKey(name)) {
                // 只投影本节点已成功取得的完整快照，原始取数轨迹保持不变。
                result = new java.util.LinkedHashMap<>(obj(preparedData.get(name)));
                result.put("query_trace",arr(result.get("query_trace")).stream()
                        .map(t -> map("endpoint",obj(t).get("endpoint"),"source","cache")).toList());
            } else {
                result = provider.loadTool(node.key(), name, request);
                if (payload == null) payload = map();
                mergePayload(payload, result);
                if (finance) facts = null;
                preparedData.put(name, result);
            }
            requiredToolFailures.remove(name);
            audit.add(map("tool",name,"status","success","step",activeStep));
            if (!finance && !codes.isEmpty()) return BusinessFacts.select(result,codes);
            if (finance && (!year.isBlank() || !codes.isEmpty() || query.detail())) {
                var selected = ModelContext.result(result);
                var materials = new java.util.LinkedHashMap<>(obj(result.get("materials")));
                materials.put("financial_records",facts().view(year,codes,true));
                selected.put("materials",materials);
                selected.put("query_trace",result.get("query_trace"));
                return selected;
            }
            return result;
        }

        if (node.strategy().financial()) {
            return financial(name, args.getOrDefault("report_period", ""));
        }

        var auditEntry = map(
                "tool", name,
                "status", "success"
        );
        audit.add(auditEntry);

        return switch (name) {
            case "get_customer_basic_info" -> map(
                    "status", "success",
                    "data", payload.get("customer_info"),
                    "business_registration", payload.get("business_registration")
            );
            case "get_equity_penetration" -> map(
                    "status", "success",
                    "data", payload.get("equity_graph"),
                    "graph_metrics",payload.getOrDefault("graph_metrics",map())
            );
            case "get_related_party_list" -> map(
                    "status", "success",
                    "related_parties", payload.get("related_parties"),
                    "internal_related_legal_flags",payload.getOrDefault("internal_related_legal_flags",map())
            );
            case "get_transaction_flows" -> map(
                    "status", "success",
                    "transactions", payload.get("transactions"),
                    "transactions_provided",payload.getOrDefault("transactions_provided",true),
                    "fund_flow_metrics",payload.getOrDefault("fund_flow_metrics",map())
            );
            case "get_data_source_status" -> map(
                    "status", "success",
                    "data_sources", payload.get("data_source_availability"),
                    "source_metadata", payload.getOrDefault("source_metadata", map()),
                    "note", payload.getOrDefault("data_source_note", "仅列示本次实际查询的数据来源，核验范围以返回材料为准。")
            );
            default -> throw new IllegalArgumentException(name);
        };
    }

    public Map<String, Object> financial(String tool, Object reportPeriodRaw) {
        var result = map(
                "tool", tool,
                "report_period", reportPeriodRaw,
                "status", "started"
        );
        audit.add(result);

        // 指标工具返回全部已算好的年度指标，本身不按年度过滤；模型传年度范围也应正常返回，
        // 不让它被下方针对单年度查询的 report_period 校验误判为失败。
        if ("calculate_financial_indicators".equals(tool)) {
            this.calculated = facts().calculated();
            return map(
                    "status", "success",
                    "indicators", calculated
            );
        }

        String cleaned = null;
        if (reportPeriodRaw instanceof String || reportPeriodRaw instanceof Integer
                || reportPeriodRaw instanceof Long) {
            cleaned = str(reportPeriodRaw).strip();
            while (cleaned.length() >= 2
                    && cleaned.charAt(0) == cleaned.charAt(cleaned.length() - 1)
                    && (cleaned.startsWith("\"") || cleaned.startsWith("'"))) {
                cleaned = cleaned.substring(1, cleaned.length() - 1).strip();
            }
        }

        if (cleaned != null && !cleaned.isEmpty() && !cleaned.matches("[0-9]{4}")) {
            result.put("status", "error");
            return map(
                    "status", "error",
                    "message", "report_period 必须是四位年度（如2025），或留空查询全部年度。"
            );
        }

        if (!Objects.equals(cleaned, reportPeriodRaw)) {
            result.put("raw_report_period", reportPeriodRaw);
        }
        result.put("report_period", cleaned);

        var periods = DataProvider.periods(rows);


        if (company.isEmpty() && !"query_financial_data".equals(tool)) {
            return map(
                    "status", "not_found",
                    "company_id", request.companyId(),
                    "message", "未找到该企业信息，请确认企业ID。"
            );
        }

        if (rows.isEmpty()) {
            return map(
                    "status", "query_financial_data".equals(tool) ? "no_data" : "error",
                    "message", "请先查询财务原始数据。"
            );
        }

        if (cleaned != null && !cleaned.isEmpty() && !periods.contains(cleaned)) {
            return map(
                    "status", "not_found",
                    "report_period", cleaned,
                    "available_periods", periods,
                    "message", "年度 " + cleaned + " 无数据"
            );
        }

        result.putAll(map("status", "success", "periods", periods));

        if ("query_financial_data".equals(tool)) {
            result.put("row_count", rows.size());

            var rawFields = new ArrayList<>();
            for (var row : rows) {
                var r = obj(row);
                var f = map();
                for (var key : List.of("report_period", "field_code", "field_name", "amount",
                        "source_system", "source_record_id")) {
                    f.put(key, r.get(key));
                }
                var isAudited = Indicators.num(r.get("is_audited"));
                f.put("is_audited", isAudited != null && isAudited != 0.0);
                rawFields.add(f);
            }

            return map(
                    "status", "success",
                    "company", company,
                    "record_count", rows.size(),
                    "periods", periods,
                    "raw_fields", rawFields
            );
        }

        var periodQuality = map();

        for (var p : periods) {
            if (!cleaned.isEmpty() && !cleaned.equals(p)) {
                continue;
            }

            var periodRows = rows.stream()
                    .filter(r -> p.equals(str(obj(r).get("report_period"))))
                    .toList();

            var availableCodes = periodRows.stream()
                    .map(r -> str(obj(r).get("field_code")))
                    .distinct()
                    .sorted()
                    .toList();

            var coreCodes = List.of("SY02", "SY07", "SY16", "SY17", "SY17_1", "SY18",
                    "SY28", "SY30", "ZCFZ38", "ZCFZ69", "ZCFZ79", "XJ25");
            var missingCore = coreCodes.stream()
                    .filter(c -> facts().amount(p,c) == null)
                    .sorted()
                    .toList();

            var allAudited = periodRows.stream()
                    .allMatch(r -> {
                        var v = Indicators.num(obj(r).get("is_audited"));
                        return v != null && v != 0.0;
                    });

            periodQuality.put(p, map(
                    "record_count", periodRows.size(),
                    "available_codes", availableCodes,
                    "missing_core_codes", missingCore,
                    "audited", allAudited
            ));
        }

        var qualityJson = obj(parse(resource("quality.json")));
        result.put("periods", new ArrayList<>(periodQuality.keySet()));

        return map(
                "status", "success",
                "period_quality", periodQuality,
                "limitations", provider.real() ? payload.getOrDefault("limitations", List.of(
                        "缺失字段不推测填充，数据完整性及审计状态以接口实际返回为准。",
                        "SY31为归母净利润，不是扣非归母净利润；缺失时回退SY30并标注口径。",
                        "ROIC未扣除受限货币资金；DSCR以XJ32资本开支总额近似维持性资本开支，ANNEX07期间口径需确认。",
                        "应收/存货周转天数按365天制；流动比率和速动比率以倍数输出。")) : qualityJson.get("limitations"),
                "source_systems", rows.stream()
                        .map(r -> str(obj(r).get("source_system")))
                        .distinct()
                        .sorted()
                        .toList(),
                "note", "所有数据为数据库返回原始字段；缺失数据不推测填充。"
        );
    }

    private static void mergePayload(Map<String,Object> target, Map<String,Object> addition) {
        addition.forEach((key,value) -> {
            // 汇总时复制映射，避免后续工具把材料和来源写入首个工具的独立快照。
            if (value instanceof Map) {
                var merged = new java.util.LinkedHashMap<>(obj(target.get(key)));
                mergePayload(merged,obj(value));
                target.put(key,merged);
            } else target.put(key,value);
        });
    }

    public List<Object> schema() {
        var result = new ArrayList<>();
        for (var name : currentTools()) {
            if (!node.onDemand() && activeStep!=null && suppliedTools.contains(name)) continue;
            if (Skills.onDemand(node.key())) {
                boolean finance = "query_financial_data".equals(name);
                String example = finance ? "按年筛选示例 "+Support.json(map("report_period",request.period(),"field_codes",List.of("SY02")))
                        : "查询全部传 {}，筛选时传 field_codes 数组，仅使用本接口字段代码。";
                result.add(map("type","function","function",map("name",name,
                        "description",provider.toolDescription(name)+"。已有结果足够时勿重复查询。"+example,
                        "parameters",QueryArguments.schema(finance,request.period()))));
                continue;
            }
            var paramName = node.strategy().financial() ? "report_period" : "unused";
            result.add(map(
                    "type", "function",
                    "function", map(
                            "name", name,
                            "description", Skills.onDemand(node.key()) ? provider.toolDescription(name) : Skills.LABELS.get(name),
                            "parameters", map(
                                    "type", "object",
                                    "properties", map(
                                            paramName, map(
                                                    "type", "string",
                                                    "description",
                                                    "report_period".equals(paramName)
                                                            ? "四位年度如2025；留空查询全部年度"
                                                            : "占位参数，无需传入"
                                            )
                                    ),
                                    "additionalProperties", false
                            )
                    )
            ));
        }
        return result;
    }
}
