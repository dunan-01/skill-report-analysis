package com.credit.support;
import com.credit.pipeline.Workflow;
import static com.credit.support.Support.map;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** 工具函数与全局配置。包含 JSON 序列化、资源加载、节点定义、请求校验等。 */
public final class Support {

    /** Jackson ObjectMapper 实例 */
    public static final ObjectMapper JSON = new ObjectMapper();

    /** 开发模式资源目录（--resources-dir）。非空时优先读取该目录中的文件，实现改 CSS/JS/HTML 后免打包热加载。 */
    private static volatile Path resourcesDir;

    public static void resourcesDir(Path dir) {
        resourcesDir = dir == null ? null : dir.toAbsolutePath().normalize();
    }

    public static Path resourcesDir() {
        return resourcesDir;
    }

    /** 构造有序 Map：map("key1", val1, "key2", val2, ...) */
    public static Map<String, Object> map(Object... entries) {
        var m = new LinkedHashMap<String, Object>();
        for (var i = 0; i < entries.length; i += 2) {
            m.put((String) entries[i], entries[i + 1]);
        }
        return m;
    }

    /** 安全转换为 Map（不是 Map 则返回空 Map） */
    public static Map<String, Object> obj(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<>();
    }

    /** 安全转换为 List（不是 List 则返回空 List） */
    public static List<Object> arr(Object o) {
        return o instanceof List ? (List<Object>) o : new ArrayList<>();
    }

    public static String str(Object o) {
        return o != null ? o.toString() : "";
    }

    public static String json(Object o) {
        try {
            return JSON.writeValueAsString(o);
        } catch (IOException e) {
            throw new IllegalArgumentException(e);
        }
    }

    public static Object parse(String s) {
        try {
            return JSON.readValue(s, Object.class);
        } catch (IOException e) {
            throw new IllegalArgumentException("JSON格式无效", e);
        }
    }

    public static String resource(String name) {
        Path dir = resourcesDir;
        if (dir != null) {
            Path file = dir.resolve(name).normalize();
            if (!file.startsWith(dir)) throw new IllegalArgumentException("资源路径无效：" + name);
            if (Files.isRegularFile(file)) {
                try {
                    return Files.readString(file, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        InputStream is = Support.class.getResourceAsStream("/" + name);
        if (is == null) {
            throw new IllegalArgumentException("缺少资源：" + name);
        }
        try (is) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void write(Path path, String content) {
        try {
            Files.createDirectories(path.toAbsolutePath().getParent());
            Files.writeString(path, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String sha(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String now() {
        return OffsetDateTime.now(ZoneOffset.ofHours(8)).toString();
    }

    public static boolean has(String regex, String input) {
        return Pattern.compile(regex).matcher(input).find();
    }

    public static String escape(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#x27;");
    }

    public static String redact(String s) {
        return s.replaceAll("(?i)\\bBearer\\s+[^\\s,;，；]+", "Bearer [已隐藏]")
                .replaceAll("(?i)\\bsk-[A-Za-z0-9_-]{8,}", "[密钥已隐藏]")
                .replaceAll("(?i)((?:api[_-]?key|access[_-]?token|password|密钥)\\s*[:=：]\\s*)[^\\s,;，；]+", "$1[已隐藏]")
                .replaceAll("(?<!\\d)\\d{11,19}(?!\\d)", "[敏感号码已隐藏]");
    }

    public static List<String> resourceFiles(String dir) {
        Path devDir = resourcesDir;
        if (devDir != null) {
            Path root = devDir.resolve(dir).normalize();
            if (root.startsWith(devDir) && Files.isDirectory(root)) {
                try (var paths = Files.walk(root)) {
                    return paths.filter(Files::isRegularFile)
                            .map(p -> dir + "/" + root.relativize(p).toString().replace('\\', '/'))
                            .sorted()
                            .toList();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        URL url = Support.class.getResource("/" + dir);
        if (url == null) {
            return List.of();
        }
        try {
            if ("file".equals(url.getProtocol())) {
                var root = Path.of(url.toURI());
                try (var paths = Files.walk(root)) {
                    return paths.filter(Files::isRegularFile)
                            .map(p -> dir + "/" + root.relativize(p).toString().replace('\\', '/'))
                            .sorted()
                            .toList();
                }
            }
            URLConnection conn = url.openConnection();
            if (conn instanceof JarURLConnection jc) {
                jc.setUseCaches(false);
                try (var jar = jc.getJarFile()) {
                    return jar.stream()
                            .filter(e -> !e.isDirectory())
                            .map(JarEntry::getName)
                            .filter(n -> n.startsWith(dir))
                            .sorted()
                            .toList();
                }
            }
            throw new IllegalStateException("不支持的资源位置：" + dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("资源路径无效：" + dir, e);
        }
    }

    public static Node node(String key) {
        return NODES.stream()
                .filter(n -> n.key().equals(key))
                .findFirst()
                .orElseThrow();
    }

    /**
     * 工作流声明执行方式与展示文案。任务使用实际数据提供方的 allowed_tools。
     */
    public record Node(String key, String skill, String label, String provider, List<String> upstream,
                String execution, String analysisLabel, List<String> focus,
                String skillDataLabel, com.credit.agent.ExecutionStrategy strategy, List<String> coreSteps) {
        public boolean core(String step) { return coreSteps.isEmpty() || coreSteps.contains(step); }
        public Node(String key,String skill,String label,String provider,List<String> upstream,String execution,
                    String analysisLabel,List<String> focus,String skillDataLabel) {
            this(key,skill,label,provider,upstream,execution,analysisLabel,focus,skillDataLabel,
                    com.credit.agent.ExecutionStrategy.defaults(),List.of());
        }
        public boolean onDemand() { return "on_demand".equals(execution); }
    }

    public record Request(String companyId, String companyName, String period, String scenario, String operator, String mode, Map<String, Object> materials, Map<String, Object> interfaceParams) {
        public Request(String companyId, String companyName, String period, String scenario, String operator, String mode, Map<String,Object> materials) {
            this(companyId, companyName, period, scenario, operator, mode, materials, Map.of());
        }
        public Request { interfaceParams = java.util.Collections.unmodifiableMap(obj(parse(json(interfaceParams)))); }

        public Map<String, Object> context() {
            return map("company_id", companyId, "company_name", companyName,
                    "report_period", period, "scenario", scenario,
                    "operator", operator, "mode", mode);
        }

        public String name() {
            return companyName.isEmpty() ? "示例制造股份有限公司" : companyName;
        }

        public void requireAgentScope() {
            if (!"agentscope".equals(mode))
                throw new IllegalArgumentException("调查仅支持 agentscope 模式。");
        }

        public static Request validate(Object input) {
            var request = fromStored(input);
            request.requireAgentScope();
            return request;
        }

        /** 旧任务仅供历史展示。所有新调查入口均要求 agentscope。 */
        public static Request fromStored(Object input) {
            if (!(input instanceof Map)) {
                throw new IllegalArgumentException("请求必须为 JSON 对象。");
            }
            var params = new LinkedHashMap<>(obj(input));
            var rawInterface = params.remove("interface_params");
            if (rawInterface != null && !(rawInterface instanceof Map)) throw new IllegalArgumentException("interface_params 须为对象");
            var interfaceParams = obj(rawInterface);
            var interfaceAllowed = Set.of("entIdNo","appId","applyNo","sceneId","projectId","entIdType","fnrptCodt","fnrptStmCl","fnrptTpcd","wthrAfrAudt","fnrptClbrCd","fnrptStcd","prjScmNumb","applyType","indIdNo","loanCustIdNo","picMapTaskId","indName","purchaser12MonInvoiceAmountTaxSum","last12MonSalesInvoiceAmountTaxSum","rel_ent_names_lv1","dtAppr","amount1","amount2","esMonths","nMths","nsrsbh","regNo","anyRelList","anyRelNoList","syncIndexNo");
            for (var e : interfaceParams.entrySet()) {
                if (!interfaceAllowed.contains(e.getKey())) throw new IllegalArgumentException("未知接口参数："+e.getKey());
                Object v=e.getValue();
                if (Set.of("rel_ent_names_lv1","anyRelList","anyRelNoList").contains(e.getKey())) {
                    if (!(v instanceof List) || arr(v).size()>100 || arr(v).stream().anyMatch(x->!(x instanceof String)||str(x).length()>256)) throw new IllegalArgumentException("关联企业名称列表无效");
                } else if (Set.of("amount1","amount2","esMonths","nMths","purchaser12MonInvoiceAmountTaxSum","last12MonSalesInvoiceAmountTaxSum").contains(e.getKey())) {
                    if (!(v instanceof Number) || !Double.isFinite(((Number)v).doubleValue())) throw new IllegalArgumentException("金额及月数接口参数须为数字");
                    if (Set.of("esMonths","nMths").contains(e.getKey()) && (new java.math.BigDecimal(str(v)).stripTrailingZeros().scale()>0 || ((Number)v).doubleValue()<0 || (e.getKey().equals("nMths") && ((Number)v).doubleValue()==0))) throw new IllegalArgumentException("成立月数须为非负整数，nMths须为正整数");
                } else if (!(v instanceof String) || str(v).length()>256 || str(v).chars().anyMatch(x->x<32)) throw new IllegalArgumentException("标识及日期接口参数须为单行文本");
            }
            var rawMaterials = params.remove("user_materials");
            if (rawMaterials == null) {
                rawMaterials = "";
            }
            if (rawMaterials instanceof String s && s.codePointCount(0, s.length()) <= 10000) {
                // valid
            } else {
                throw new IllegalArgumentException("用户材料须为不超过10000字的文本。");
            }
            var allowed = Set.of("company_id", "company_name", "report_period", "scenario", "operator", "mode");
            if (!allowed.containsAll(params.keySet())) {
                throw new IllegalArgumentException("请求包含不支持的参数。");
            }
            var cleaned = new HashMap<String, String>();
            for (var key : allowed) {
                var val = params.getOrDefault(key, "mode".equals(key) ? "agentscope" : "");
                if (val instanceof String sv && sv.codePointCount(0, sv.length()) <= 200 && sv.chars().noneMatch(c -> c < 32)) {
                    cleaned.put(key, sv.strip());
                } else {
                    throw new IllegalArgumentException("参数须为不超过200字的单行文本。");
                }
            }
            if (!cleaned.get("company_id").matches("[A-Za-z0-9_-]{1,64}")
                    || !cleaned.get("report_period").matches("[0-9]{4}")
                    || !Set.of("agentscope", "offline").contains(cleaned.get("mode"))
                    || cleaned.get("scenario").isEmpty()
                    || cleaned.get("operator").isEmpty()) {
                throw new IllegalArgumentException("参数无效，请检查企业 ID、四位报告年度、调查场景和操作人。");
            }
            var materials = ((String) rawMaterials).isBlank()
                    ? map()
                    : map("text", rawMaterials);
            return new Request(cleaned.get("company_id"), cleaned.get("company_name"),
                    cleaned.get("report_period"), cleaned.get("scenario"),
                    cleaned.get("operator"), cleaned.get("mode"), materials, interfaceParams);
        }
    }

    /** 工作流节点清单，唯一来源为 config/workflow.json（见 Workflow）。 */
    public static final List<Node> NODES = Workflow.load();
}
