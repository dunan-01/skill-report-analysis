package com.credit;

import static com.credit.Support.arr;
import static com.credit.Support.json;
import static com.credit.Support.map;
import static com.credit.Support.obj;
import static com.credit.Support.parse;
import static com.credit.Support.resource;
import static com.credit.Support.str;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class Validators {

    final List<String> errors;
    final List<String> warnings;

    static final Map<String, Object> SPECS;

    static {
        SPECS = obj(parse(resource("validator-specs.json")));
    }

    Validators() {
        errors = new ArrayList<>();
        warnings = new ArrayList<>();
    }

    static Map<String, Object> validate(String type, Object data) {
        var v = new Validators();
        var t = type;
        switch (t) {
            case "financial", "equity", "industry", "due_diligence":
                v.text(t, str(data));
                break;
            case "policy":
                v.policy(obj(data));
                break;
            case "related_party":
                v.related(obj(data));
                break;
            case "verification":
                v.verification(obj(data));
                break;
            case "risk_extraction":
                v.extraction(obj(data));
                break;
            case "risk_evidence":
                v.financialData(obj(data));
                break;
            default:
                throw new IllegalArgumentException("Unsupported validation type: " + t);
        }
        return map(
                "passed", v.errors.isEmpty(),
                "errors", v.errors,
                "warnings", v.warnings
        );
    }

    static boolean truth(Object x) {
        if (x == null) return false;
        if (x.equals(false)) return false;
        if (x instanceof Number n && n.doubleValue() == 0.0) return false;
        if (x instanceof String s && s.isEmpty()) return false;
        if (x instanceof Collection c && c.isEmpty()) return false;
        if (x instanceof Map m && m.isEmpty()) return false;
        return true;
    }

    static int count(String text, String keyword) {
        return (text.length() - text.replace(keyword, "").length()) / keyword.length();
    }

    static String firstChars(String s, int n) {
        return s.substring(0, s.offsetByCodePoints(0, Math.min(s.codePointCount(0, s.length()), n)));
    }

    void requireText(String text, List<Object> required, String prefix) {
        for (var item : required) {
            if (!text.contains(str(item))) {
                errors.add(prefix + str(item));
            }
        }
    }

    void requiredKeys(Map<String, Object> data, List<String> keys, String prefix) {
        for (var key : keys) {
            if (!data.containsKey(key)) {
                errors.add(prefix + key);
            }
        }
    }

    void text(String type, String content) {
        var specs = obj(SPECS.get(type));
        requireText(content, arr(specs.get("REQUIRED_SECTIONS")), "缺少必需章节：");

        if ("due_diligence".equals(type)) {
            if (!content.contains("红线预警")) {
                errors.add("缺少红线预警标注");
            }

            var metrics = arr(specs.get("FINANCIAL_METRICS")).stream()
                    .map(m -> str(m).split("：")[0])
                    .filter(m -> !content.contains(m))
                    .toList();
            if (!metrics.isEmpty()) {
                warnings.add("缺少财务指标：" + String.join(",", metrics));
            }

            if (!content.contains("数据来源")) {
                errors.add("缺少数据来源标注");
            } else if (count(content, "数据来源") < 5) {
                warnings.add("数据来源引用较少(" + count(content, "数据来源") + "处)");
            }

            if (!content.contains("建议额度")) {
                errors.add("缺少授信建议");
            } else if (!content.contains("测算依据") && !content.contains("测算逻辑")) {
                errors.add("授信建议缺少测算依据");
            }

            if (!content.contains("真实性验证")) {
                errors.add("缺少经营真实性验证");
            } else if (!content.contains("交叉验算") && !content.contains("交叉验证")) {
                warnings.add("建议增加交叉验算内容");
            }
        } else if ("equity".equals(type)) {
            if (!content.toLowerCase(Locale.ROOT).contains("mermaid")) {
                errors.add("缺少 Mermaid 股权穿透图");
            }
        }

        var indicators = arr(specs.get("FINANCIAL_INDICATORS")).stream()
                .map(m -> str(m).split("：")[0])
                .filter(m -> !content.contains(m))
                .toList();

        if ("financial".equals(type)) {
            if (!indicators.isEmpty()) {
                errors.add("缺少核心指标：" + String.join(",", indicators));
            }
            if (!content.contains("红线") && !content.contains("红色警示")) {
                warnings.add("未包含红线核查信息");
            }
        } else if ("equity".equals(type)) {
            for (var ind : indicators) {
                errors.add(type.equals("industry") ? "缺少必需财务指标：" : "缺少核心指标：" + ind);
            }
        } else if (!"due_diligence".equals(type)) {
            for (var ind : indicators) {
                errors.add(type.equals("industry") ? "缺少必需财务指标：" : "缺少核心指标：" + ind);
            }
        }

        if ("equity".equals(type)) {
            if (!content.contains("红线核查") && !content.contains("R1-R6")) {
                errors.add("缺少红线核查（R1-R6）");
            }
            var redLines = (List<Object>) arr(specs.get("RED_LINES"));
            long redCount = redLines.stream().filter(rl -> content.contains(str(rl))).count();
            if (redCount < 6) {
                warnings.add("仅覆盖" + redCount + "条红线，建议补充");
            }
        } else if (!"financial".equals(type) && !"due_diligence".equals(type)) {
            if (!content.contains("来源") && !content.contains("Source")) {
                errors.add("缺少数据来源标注");
            }
            if (!content.contains("数据日期") && !content.contains("截至")) {
                warnings.add("建议添加数据日期标注");
            }
            if (!content.contains("红线") && !content.contains("Red Line")) {
                errors.add("缺少合规红线核查");
            }
            var redLines = arr(specs.get("RED_LINES"));
            if (redLines.stream().noneMatch(rl -> content.contains(str(rl)))) {
                warnings.add("未发现明确的红线编号（I1-I6）");
            }
        }

        var stripped = content;
        int idx = content.indexOf("免责声明");
        if (idx < 0) idx = content.indexOf("重要声明");
        if (idx >= 0) {
            stripped = firstChars(content.substring(idx), 500).replace("", "");
        }

        for (var phrase : arr(specs.get("FORBIDDEN_PHRASES"))) {
            if (stripped.contains(str(phrase))) {
                errors.add("包含禁用词：" + str(phrase));
            }
        }

        if (!content.contains("免责声明") && !content.contains("重要声明")) {
            if (!"industry".equals(type) || !content.contains("不构成")) {
                errors.add("缺少免责声明");
            }
        }

        if ("financial".equals(type) && !content.contains("数据来源")) {
            warnings.add("未标注数据来源");
        }

        if ("equity".equals(type) && count(content, "数据来源") < 3) {
            warnings.add("数据来源引用较少(" + count(content, "数据来源") + "处)");
        }

        if ("industry".equals(type)) {
            if (!content.contains("情景分析")) {
                warnings.add("建议添加情景分析（乐观/中性/悲观）");
            } else {
                var scenarios = List.of("乐观", "中性", "悲观").stream()
                        .filter(s -> content.contains(s))
                        .toList();
                if (scenarios.size() < 3) {
                    warnings.add("情景分析缺少：" + String.join(",", scenarios));
                }
            }
        }
    }

    void policy(Map<String, Object> data) {
        var keys = List.of(
                "analysis_meta", "policy_context", "summary",
                "focus_indicators", "key_findings", "transmission_path",
                "impact_assessment", "differentiated_impact", "trend_prediction",
                "risk_alerts", "credit_strategy_suggestions", "raw_report",
                "disclaimer"
        );
        for (var key : keys) {
            if (!data.containsKey(key) || data.get(key) == null) {
                errors.add("缺少字段：" + key);
            }
        }

        var meta = obj(data.get("analysis_meta"));
        if (!truth(meta.get("dimension"))) {
            errors.add("analysis_meta.dimension不能为空");
        }

        var signal = meta.get("overall_signal");
        if (signal != null && !List.of("positive", "negative", "neutral").contains(signal)) {
            errors.add("analysis_meta.overall_signal必须为positive/negative/neutral");
        }

        if (!truth(meta.get("data_as_of"))) {
            warnings.add("analysis_meta.data_as_of未标注数据截止时间");
        }

        var fi = arr(data.get("focus_indicators"));
        if (fi.size() < 4) {
            errors.add("focus_indicators数量不足(" + fi.size() + ")，至少需4个");
        } else if (fi.size() > 8) {
            warnings.add("focus_indicators数量偏多(" + fi.size() + ")，建议不超过8个");
        }

        for (int i = 0; i < fi.size(); i++) {
            var item = obj(fi.get(i));
            var name = str(item.get("name"));
            if (!truth(item.get("name"))) {
                errors.add("focus_indicators[" + i + "].name不能为空");
            }
            if (!truth(item.get("value"))) {
                errors.add("focus_indicators[" + i + "].value不能为空");
            }
            if (!truth(item.get("data_source"))) {
                warnings.add("focus_indicators[" + i + "].data_source未标注");
            }
            if (!truth(item.get("publish_date"))) {
                warnings.add("focus_indicators[" + i + "].publish_date未标注");
            }
            var conf = item.get("confidence");
            if (conf != null && !(conf instanceof Boolean)) {
                if (conf instanceof Integer || conf instanceof Long) {
                    long cv = ((Number) conf).longValue();
                    if (cv < 0 || cv > 100) {
                        errors.add("focus_indicators[" + i + "].confidence超出0-100范围");
                    }
                } else {
                    errors.add("focus_indicators[" + i + "].confidence超出0-100范围");
                }
            }
        }

        var kf = arr(data.get("key_findings"));
        if (kf.size() < 4) {
            errors.add("key_findings数量不足(" + kf.size() + ")，至少需4个");
        } else if (kf.size() > 6) {
            warnings.add("key_findings数量偏多(" + kf.size() + ")，建议不超过6个");
        }
        for (int i = 0; i < kf.size(); i++) {
            if (!truth(obj(kf.get(i)).get("affected_segments"))) {
                errors.add("key_findings[" + i + "].affected_segments不能为空");
            }
        }

        var tp = obj(data.get("transmission_path"));
        var chain = arr(tp.get("chain"));
        int cs = chain.size();
        if (cs < 3) {
            errors.add("transmission_path.chain长度不足(" + cs + ")，至少需3个节点");
        } else if (cs > 5) {
            warnings.add("transmission_path.chain长度偏长(" + cs + ")，建议不超过5个节点");
        }

        var ra = arr(data.get("risk_alerts"));
        if (ra.size() < 2) {
            errors.add("risk_alerts数量不足(" + ra.size() + ")，至少需2个");
        } else if (ra.size() > 4) {
            warnings.add("risk_alerts数量偏多(" + ra.size() + ")，建议不超过4个");
        }
        for (int i = 0; i < ra.size(); i++) {
            var alert = obj(ra.get(i));
            if (!List.of("high", "medium", "low").contains(str(alert.get("level")))) {
                errors.add("risk_alerts[" + i + "].level必须为high/medium/low");
            }
            if ("high".equals(alert.get("level")) && !truth(alert.get("suggestion"))) {
                errors.add("risk_alerts[" + i + "].high级别必须包含suggestion");
            }
        }

        var disc = str(data.get("disclaimer"));
        if (disc.strip().codePointCount(0, disc.strip().length()) < 50) {
            errors.add("disclaimer不能为空或过短(至少50字符)");
        }
        if (!disc.contains("不构成") && !disc.contains("仅供参考")) {
            warnings.add("disclaimer可能缺少'不构成投资建议'或'仅供参考'等关键声明");
        }
    }

    void related(Map<String, Object> data) {
        var name = str(data.get("customer_name")).strip();
        var code = str(data.get("credit_code")).strip();
        var scenario = str(data.get("business_scenario")).strip();

        if (name.isEmpty()) errors.add("客户名称为空");
        if (code.isEmpty()) errors.add("统一社会信用代码为空");
        if (scenario.isEmpty()) errors.add("排查场景为空");

        if (!code.isEmpty() && !code.matches("[0-9A-HJ-NPQRTUWXY]{2}\\d{6}[0-9A-HJ-NPQRTUWXY]{10}|91110000MA\\d{3}XXXX")) {
            errors.add("统一社会信用代码格式错误: " + code);
        }

        if (!scenario.isEmpty() && !List.of("贷前排查", "贷中监控", "贷后预警").contains(scenario)) {
            errors.add("排查场景无效: " + scenario);
        }

        double existingBalance = Indicators.num(data.getOrDefault("existing_credit_balance", 0)).doubleValue();
        double appAmount = Indicators.num(data.getOrDefault("application_amount", 0)).doubleValue();

        if (existingBalance < 0) {
            errors.add("existing_credit_balance为负数: " + String.valueOf(data.get("existing_credit_balance")));
        }
        if (appAmount < 0) {
            errors.add("application_amount为负数: " + String.valueOf(data.get("application_amount")));
        }
        if (existingBalance > 0 && appAmount > existingBalance * 3.0) {
            warnings.add("申请金额(" + String.valueOf(data.get("application_amount"))
                    + ")超过现有授信余额(" + String.valueOf(data.get("existing_credit_balance")) + ")的3倍");
        }
    }

    void verification(Map<String, Object> data) {
        requiredKeys(data, List.of("报告基本信息", "材料分类汇总", "反欺诈检测结果", "异常信号汇总", "建议核实清单", "覆盖度说明", "数据来源与免责说明"), "必填章节缺失:");

        if (data.containsKey("报告基本信息")) {
            var info = obj(data.get("报告基本信息"));
            requiredKeys(info, List.of("企业名称", "评估时间", "适用行业", "输入材料清单"), "报告基本信息缺少字段:");

            if (info.containsKey("评估时间")) {
                try {
                    var dateStr = str(info.get("评估时间"));
                    var parts = dateStr.split("-");
                    if (parts.length != 3 || parts[0].length() != 4) {
                        throw new IllegalArgumentException();
                    }
                    LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                } catch (Exception e) {
                    errors.add("评估时间格式错误，应为YYYY-MM-DD");
                }
            }
        }

        if (data.containsKey("反欺诈检测结果")) {
            var results = arr(data.get("反欺诈检测结果"));
            if (results.isEmpty()) {
                errors.add("反欺诈检测结果为空，应至少包含1个检测点");
            } else {
                for (int i = 0; i < results.size(); i++) {
                    var item = obj(results.get(i));
                    requiredKeys(item, List.of("验证目标", "数据来源", "比对结果", "推理过程", "检测结论"), "第" + (i + 1) + "条检测缺少字段:");
                    if (item.containsKey("检测结论")) {
                        var valid = List.of("未发现异常", "存在异常信号", "待核实");
                        if (valid.stream().noneMatch(v -> v.equals(str(item.get("检测结论"))))) {
                            errors.add("第" + (i + 1) + "条检测结论无效");
                        }
                    }
                }
            }
        }

        if (data.containsKey("覆盖度说明")) {
            var cats = List.of("财务造假类", "经营虚假类", "身份与资质类", "抵押物类");
            var cov = obj(data.get("覆盖度说明"));
            for (var cat : cats) {
                if (!cov.containsKey(cat)) {
                    warnings.add("覆盖度说明缺少" + cat);
                }
            }
        }

        disclaimer(data, false);
    }

    void extraction(Map<String, Object> data) {
        requiredKeys(data, List.of("报告基本信息", "【企业标签画像】", "【风险结构化分析】", "完整性声明", "数据来源与免责说明"), "必填章节缺失:");

        if (data.containsKey("报告基本信息")) {
            var info = obj(data.get("报告基本信息"));
            requiredKeys(info, List.of("企业名称", "提取时间", "适用行业", "输入材料清单"), "报告基本信息缺少字段:");
        }

        if (data.containsKey("【企业标签画像】")) {
            var tags = obj(data.get("【企业标签画像】"));
            if (!tags.containsKey("行业分类")) {
                errors.add("标签画像缺少行业分类");
            } else {
                var cat = str(tags.get("行业分类"));
                if (!cat.contains(">")) {
                    errors.add("行业分类未按四级格式展示（应包含门类>大类>中类>小类）");
                } else {
                    int levels = cat.split(">", -1).length;
                    if (levels < 4) {
                        errors.add("行业分类层级不足(" + levels + "级)，需要至少4级");
                    }
                }
            }
            for (var dim : List.of("基础属性", "经营特征", "风险特征", "外部环境")) {
                if (!tags.containsKey(dim)) {
                    warnings.add("标签画像缺少" + dim);
                }
            }
        }

        if (data.containsKey("【风险结构化分析】")) {
            var risk = obj(data.get("【风险结构化分析】"));
            if (!risk.containsKey("风险点总数")) {
                errors.add("风险结构化分析缺少风险点总数声明");
            }

            var keys = risk.keySet().stream()
                    .filter(k -> !"风险点总数".equals(k))
                    .toList();
            if (keys.isEmpty()) {
                errors.add("未找到任何风险点分析");
            } else {
                for (var key : keys) {
                    var rp = obj(risk.get(key));
                    requiredKeys(rp, List.of("风险定义", "企业风险原文描述", "风险分析方向", "数据来源说明", "适用场景", "建议关注事项"), "风险点[" + key + "]缺少字段:");
                }
            }
        }

        disclaimer(data, true);

        var json = json(data);
        for (var level : List.of("高风险", "中风险", "低风险")) {
            if (json.contains(level)) {
                errors.add("提取结果中包含风险等级判定词'" + level + "'");
            }
        }
        for (var vague : List.of("相关", "某些", "适当", "尽量", "原则上")) {
            if (json.contains(vague)) {
                warnings.add("定性描述中包含模糊词'" + vague + "'");
            }
        }
    }

    void disclaimer(Map<String, Object> data, boolean isExtraction) {
        if (!data.containsKey("数据来源与免责说明")) {
            errors.add("免责声明章节缺失");
            return;
        }
        var disc = str(data.get("数据来源与免责说明"));
        boolean missingNotConstitute = !disc.contains("不构成");
        if (missingNotConstitute) {
            errors.add("免责声明缺少'不构成'关键词");
        }
        if (!isExtraction || !missingNotConstitute) {
            if (!disc.contains("仅供参考")) {
                errors.add("免责声明缺少'仅供参考'关键词");
            }
        }
    }

    static String differenceText(double diff, Map<String, Object> data) {
        boolean allIntegral = List.of("总资产", "总负债", "所有者权益").stream()
                .map(data::get)
                .allMatch(v -> v instanceof Integer || v instanceof Long);
        return allIntegral ? Long.toString((long) diff) : Double.toString(diff);
    }

    void financialData(Map<String, Object> data) {
        var ta = Indicators.num(data.get("总资产"));
        var tl = Indicators.num(data.get("总负债"));
        var equity = Indicators.num(data.get("所有者权益"));

        if (ta != null && tl != null && equity != null) {
            double diff = Math.abs(ta - (tl + equity));
            if (diff > ta * 0.01) {
                errors.add("资产负债表不平衡: 总资产=" + String.valueOf(data.get("总资产"))
                        + ", 总负债=" + String.valueOf(data.get("总负债"))
                        + ", 所有者权益=" + String.valueOf(data.get("所有者权益"))
                        + ", 差值=" + differenceText(diff, data));
            }
        }

        int periods = arr(data.get("periods")).size();
        if (periods < 2) {
            errors.add("财务数据periods不足(" + periods + ")，至少需要2个期间");
        }

        var missing = List.of("营业收入", "营业成本", "净利润", "经营现金流", "总资产", "总负债", "应收账款", "存货")
                .stream()
                .filter(k -> data.get(k) == null)
                .toList();
        if (!missing.isEmpty()) {
            errors.add("缺少必需财务字段: " + String.join(",", missing));
        }
    }
}
