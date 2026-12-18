package com.credit;

import static com.credit.Support.arr;
import static com.credit.Support.map;
import static com.credit.Support.obj;
import static com.credit.Support.parse;
import static com.credit.Support.resource;
import static com.credit.Support.str;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class Toolbox {

    final DataProvider provider;
    final Support.Node node;
    final Support.Request request;
    Map<String, Object> payload;
    final Map<String, Object> company;
    final List<Object> rows;
    Map<String, Object> calculated = map();
    final List<Object> audit = new ArrayList<>();
    final List<Object> validations = new ArrayList<>();
    final List<Object> skillStepEvents = new ArrayList<>();
    final Set<String> successfulTools = new java.util.LinkedHashSet<>();
    final Map<String, Object> preparedData = map();
    final Set<String> requiredToolsAttempted = new java.util.LinkedHashSet<>();
    final Map<String,Object> requiredToolFailures = map();
    private FinancialFacts facts;
    Checkpoint checkpoint;
    boolean degraded;
    String activeStep;

    FinancialFacts facts() {
        if (facts == null) {
            var records = rows != null ? rows : arr(obj(obj(preparedData.get("query_financial_data")).get("materials")).get("financial_records"));
            facts = new FinancialFacts(records,request.period());
        }
        return facts;
    }

    boolean hasFinancialData() {
        return rows != null || preparedData.containsKey("query_financial_data");
    }

    String model;

    Toolbox(Support.Node node, Support.Request request) {
        this(node, request, DataProvider.configured(Map.of()));
    }

    Toolbox(Support.Node node, Support.Request request, DataProvider provider) {
        this(node, request, Set.of("financial", "related_party").contains(node.key())
                ? provider.load(node.key(), request) : null, provider);
    }

    Toolbox(Support.Node node, Support.Request request, Map<String, Object> initialPayload) {
        this(node, request, initialPayload, DataProvider.configured(Map.of()));
    }

    private Toolbox(Support.Node node, Support.Request request, Map<String, Object> initialPayload, DataProvider provider) {
        this.provider = provider;
        this.node = node;
        this.request = request;
        this.payload = initialPayload;
        this.company = this.payload != null ? obj(this.payload.get("company")) : null;
        this.rows = node.key().equals("financial") ? arr(this.payload.get("records")) : null;
    }

    List<String> availableTools() {
        return Skills.onDemand(node.key()) ? provider.tools(node.key()) : Skills.tools(node.key());
    }
    List<String> currentTools() {
        return Skills.onDemand(node.key()) && activeStep == null ? List.of() : availableTools();
    }
    void requirePreparedData() {
        if (Skills.onDemand(node.key())) return;
        var missing = Skills.tools(node.key()).stream().filter(t -> !successfulTools.contains(t)).toList();
        if (!missing.isEmpty()) throw new IllegalStateException("数据准备未完成，禁止启动分析或生成报告：" + String.join("、", missing));
    }

    Map<String, Object> call(String name, Map<String, Object> args) {
        if (!availableTools().contains(name)) {
            throw new IllegalArgumentException("未知工具: " + name);
        }

        if (Skills.onDemand(node.key())) {
            if (activeStep == null)
                throw new IllegalArgumentException("仅调查步骤中可以调用查询工具："+name);
            boolean finance = name.equals("query_financial_data");
            String year = str(args.get("report_period")).strip().replaceFirst("年(?:度)?$","");
            var codes = arr(args.get("field_codes")).stream().map(Support::str).map(String::strip).distinct().toList();
            if ((finance && !year.isEmpty() && (!year.matches("[0-9]{4}") || year.compareTo(request.period())>0))
                    || (args.containsKey("field_codes") && !(args.get("field_codes") instanceof List<?>))
                    || codes.size()>30 || codes.stream().anyMatch(c -> !c.matches("[A-Za-z0-9_().-]{1,64}")))
                throw new IllegalArgumentException("report_period请传四位年度或空字符串，不得晚于"+request.period()+"；field_codes最多30个，须为SY02等代码，不接受中文名称、路径或年度范围。查看全部年度请省略report_period，展开明细用detail=true");
            var result = provider.loadTool(node.key(), name, request);
            if (finance) facts = null;
            preparedData.put(name, result);
            requiredToolFailures.remove(name);
            if (payload == null) payload = map();
            mergePayload(payload, result);
            audit.add(map("tool",name,"status","success","step",activeStep));
            if (!finance && !codes.isEmpty()) return BusinessFacts.select(result,codes);
            if (finance && (!year.isBlank() || !codes.isEmpty() || Boolean.TRUE.equals(args.get("detail")))) {
                var selected = ModelContext.result(result);
                var materials = new java.util.LinkedHashMap<>(obj(result.get("materials")));
                materials.put("financial_records",facts().view(year,codes,true));
                selected.put("materials",materials);
                selected.put("query_trace",result.get("query_trace"));
                return selected;
            }
            return result;
        }

        if (node.key().equals("financial")) {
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

    Map<String, Object> financial(String tool, Object reportPeriodRaw) {
        var result = map(
                "tool", tool,
                "report_period", reportPeriodRaw,
                "status", "started"
        );
        audit.add(result);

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

        if ("query_financial_data".equals(tool)) {
            this.calculated = map();
        }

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

        if ("calculate_financial_indicators".equals(tool)) {
            this.calculated = facts().calculated();
            return map(
                    "status", "success",
                    "indicators", calculated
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
            if (value instanceof Map && target.get(key) instanceof Map) mergePayload(obj(target.get(key)),obj(value));
            else target.put(key,value);
        });
    }

    List<Object> schema() {
        var result = new ArrayList<>();
        for (var name : currentTools()) {
            if (Skills.onDemand(node.key()) && "query_financial_data".equals(name)) {
                result.add(map("type","function","function",map("name",name,
                        "description","查询年度财报。默认核心摘要，按年度、科目代码筛选或用 detail 查询全部年度科目与计算指标。",
                        "parameters",map("type","object","additionalProperties",false,"properties",map(
                                "report_period",map("type","string","description","可选，四位年度"),
                                "field_codes",map("type","array","maxItems",30,"items",map("type","string")),
                                "detail",map("type","boolean","description","展开全部科目及指标"))))));
                continue;
            }
            if (Skills.onDemand(node.key())) {
                result.add(map("type","function","function",map("name",name,
                        "description",provider.toolDescription(name)+"。可用 field_codes 精确查询字段及状态。",
                        "parameters",map("type","object","additionalProperties",false,"properties",map(
                                "unused",map("type","string"),
                                "field_codes",map("type","array","maxItems",30,"items",map("type","string")))))));
                continue;
            }
            var paramName = node.key().equals("financial") ? "report_period" : "unused";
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
