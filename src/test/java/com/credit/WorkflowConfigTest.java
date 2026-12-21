package com.credit;
import com.credit.support.Support;
import com.credit.agent.Skills;
import com.credit.agent.Toolbox;
import com.credit.agent.AgentScopeAgent;
import com.credit.support.AuditTrail;
import com.credit.data.DataProvider;
import com.credit.guard.ConfigCheck;
import java.util.Map;
import com.credit.pipeline.Workflow;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.credit.support.Support.*;

/** config/workflow.json 加载与 --resources-dir 热加载的回归测试。 */
public final class WorkflowConfigTest {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }

    static void rejects(String config, String expected) {
        try {
            Workflow.parse(config);
        } catch (IllegalArgumentException invalid) {
            check(invalid.getMessage() != null && invalid.getMessage().contains(expected),
                    "expected '" + expected + "' in: " + invalid.getMessage());
            return;
        }
        throw new AssertionError("expected workflow config rejection: " + expected);
    }

    public static void main(String[] args) throws Exception {
        String source = Files.readString(Path.of("config", "workflow.json"));
        var fromFile = Workflow.parse(source);
        check(fromFile.size() == 9, "nine enabled workflow nodes");
        check(fromFile.equals(Support.NODES), "Support.NODES loaded from config/workflow.json");
        check(Support.NODES.get(0).key().equals("industry") && Support.NODES.get(8).key().equals("enterprise_warning"), "order preserved");
        check(Support.node("due_diligence").upstream().equals(List.of("industry","equity","financial")), "due_diligence waits for all three analyses");
        check(Support.node("enterprise_warning").upstream().equals(List.of("related_party", "risk_extraction", "verification", "risk_evidence","due_diligence")), "dependencies preserved");
        check(Support.node("related_party").upstream().equals(List.of("equity","financial")), "related party depends on equity and financial");
        check(Support.node("risk_extraction").upstream().equals(List.of("financial")), "extraction depends on financial");
        check(resource("workflow.json").equals(source), "packaged workflow.json matches config source");
        check(Support.node("financial").onDemand() == false && Support.node("industry").onDemand(), "execution from config");
        check(Skills.tools("financial").equals(List.of("query_financial_data", "calculate_financial_indicators", "get_data_quality_summary")), "prefetch tools from config");
        check(Skills.focus("financial").size() == 3 && Skills.analysisLabel("financial").contains("偿债"), "display copy from config");
        check(Skills.LABELS.get("query_equity_graph").equals("查询股权图谱及关联企业线索"), "tool labels from config");
        check(Skills.toolLabel("due_diligence", "query_skill_data").equals("查询客户档案、财报及走访与征信材料覆盖"), "skill data label from config");
        check(Workflow.toolLabels().size() == 15, "all tool labels loaded");

        var config=ConfigCheck.provider(Map.of());
        var providers=obj(config.get("providers"));
        var related=obj(providers.get("related_party"));
        var custom=List.of("get_data_source_status","get_customer_basic_info");
        related.put("allowed_tools",custom);
        var temp=Files.createTempFile("provider-tool-order-", ".json");
        Files.writeString(temp,json(config));
        var env=Map.of("DATA_PROVIDER_CONFIG",temp.toString());
        ConfigCheck.validate(env);
        var provider=DataProvider.configured(env);
        var request=SharedInterfacesTest.request();
        var box=new Toolbox(node("related_party"),request,provider);
        check(box.availableTools().equals(custom),"external provider controls registered prefetch tools");
        var trail=new AuditTrail(Files.createTempDirectory("prefetch-order-"),request);
        AgentScopeAgent.prepareData(box,trail);
        check(List.copyOf(box.preparedData.keySet()).equals(custom),"prefetch follows provider subset and order");
        var plan=arr(Skills.workflows(provider).get("related_party")).stream()
                .map(x->str(arr(x).get(0))).filter(x->x.startsWith("tool:")).toList();
        check(plan.equals(custom.stream().map(t->"tool:"+t).toList()),"UI order matches actual tools");
        ConfigCheckTest.expect("未知工具",()->box.call("get_equity_penetration",map()));
        ConfigCheckTest.expect("不允许",()->provider.loadTool("financial","query_financial_data",request));
        related.remove("allowed_tools");
        ConfigCheckTest.expect("allowed_tools",()->ConfigCheck.checkWorkflowAgainstProvider(NODES,Skills.LABELS,config));
        related.put("allowed_tools",List.of("get_customer_basic_info","get_customer_basic_info"));
        ConfigCheckTest.expect("不重复",()->ConfigCheck.checkWorkflowAgainstProvider(NODES,Skills.LABELS,config));
        related.put("allowed_tools",List.of("calculate_financial_indicators"));
        ConfigCheckTest.expect("不支持",()->ConfigCheck.checkWorkflowAgainstProvider(NODES,Skills.LABELS,config));

        // 配置错误必须在加载时失败，而不是带着半可用工作流启动。
        rejects("{\"nodes\":[]}", "缺少 nodes");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"\"}]}", "required_tool");
        rejects("{\"nodes\":[{\"key\":\"Bad-Key\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\"}]}", "key 格式无效");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\"},{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\"}]}", "重复");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"upstream\":[\"missing\"]}]}", "未知上游");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"upstream\":[\"a\"]}]}", "不能依赖自身");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"upstream\":[\"b\"]},"
                + "{\"key\":\"b\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"upstream\":[\"a\"]}]}", "循环依赖");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"enabled\":false},"
                + "{\"key\":\"b\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"upstream\":[\"a\"]}]}", "已停用");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"enabled\":\"yes\"}]}", "enabled 须为布尔值");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"execution\":\"unknown\"}]}", "execution 只能是 on_demand 或 prefetch");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"execution\":\"prefetch\"}]}", "策略无效");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"tools\":[\"query_financial_data\"]}]}", "不应声明 tools");
        rejects("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"upstream\":\"b\"}]}", "upstream 须为字符串数组");
        var one = Workflow.parse("{\"nodes\":[{\"key\":\"a\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\",\"enabled\":false},"
                + "{\"key\":\"b\",\"skill\":\"s\",\"label\":\"L\",\"required_tool\":\"t\"}]}");
        check(one.size() == 1 && one.get(0).key().equals("b"), "disabled node excluded from enabled list");

        // --resources-dir 热加载：源码目录优先、缺省回退 classpath、改动立即可见、拒绝路径穿越。
        Path dir = Files.createTempDirectory("resources-");
        Files.createDirectories(dir.resolve("templates"));
        Files.writeString(dir.resolve("templates/note.md"), "dev");
        Files.writeString(dir.resolve("app.css"), "/* hot-reload-override */");
        Support.resourcesDir(dir);
        try {
            check(resource("app.css").equals("/* hot-reload-override */"), "resources-dir overrides classpath resource");
            check(resource("index.html").contains("app.js"), "missing file falls back to classpath");
            check(resourceFiles("templates").equals(List.of("templates/note.md")), "resources-dir file listing");
            Files.writeString(dir.resolve("app.css"), "/* second edit */");
            check(resource("app.css").equals("/* second edit */"), "edited file read again without restart");
            try {
                resource("../config/workflow.json");
                throw new AssertionError("path traversal must be rejected");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("资源路径无效"), "path traversal rejected");
            }
        } finally {
            Support.resourcesDir(null);
        }
        check(resource("app.css").length() > 100 && !resource("app.css").contains("hot-reload-override"), "classpath restored after reset");
        System.out.println("PASS " + checks + " workflow config and resource hot-reload assertions");
    }
}
