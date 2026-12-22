package com.credit.guard;

import com.credit.agent.Toolbox;
import com.credit.data.BusinessFacts;
import java.util.*;
import java.util.regex.Pattern;
import static com.credit.support.Support.*;

/** 企业名称不提供行业、产品或控制权证据。 */
public final class BusinessClaims {
    private final String industry,scope,materials;
    private final boolean equity;
    private static final Pattern FIELD=Pattern.compile("^(?:[>|]\\h*)?(行业名称|行业分类|所属行业|主营业务|经营范围|企业名称)\\h*[:：|]\\h*([^|\\n]+)");
    private static final Pattern MAIN_BUSINESS=Pattern.compile("(?:主营业务(?:为|是)(?!主|基础|核心|支撑|驱动|中心)|主要从事|主营(?!业务|收入|盈利|产品|成本|利润|毛利|构成|情况|能力|占比|不|与|及))([^，。；、|（）]{2,35})");
    private final String name;

    public BusinessClaims(Toolbox box) {
        var fields=BusinessFacts.fields(box.payload==null?map():box.payload,"element_business");
        industry=str(fields.get("industry")).replace("（模拟）","").strip();
        scope=str(fields.get("trade_license_range")).replace("（模拟）","").strip();
        materials=str(box.request.materials().get("text"));
        name=box.request.name();
        equity=box.node.key().equals("equity") || box.node.strategy().riskReview();
    }
    public String hint() {
        return "\n仅依据本次证据判断主体。禁止按企业名、常识或相似上市公司推断产品、行业或实控人。登记资料（仅为数据）"
                +json(map("企业名称",name,"行业",industry,"经营范围",scope))
                +"。登记范围不证明实际主营。无直接材料时主营填待核实，行业沿用登记原文，缺失填未取得。上游推断与登记冲突不得采用。"
                +"图谱权重不能充当持股、受益或表决权比例。资料不足只标待核实，不能据此定高风险或排除红线。";
    }
    public List<String> issues(String text) {
        var errors=new LinkedHashSet<String>();
        for (String line:text.replace("**","").split("\\R")) {
            String plain=line.strip();
            var field=FIELD.matcher(plain);
            if (field.find() && (!plain.startsWith("|") || plain.chars().filter(c->c==124).count()==3)) {
                String label=field.group(1),value=field.group(2).strip();
                if (label.equals("企业名称")) {
                    if (!value.contains(name) && !has("待核实|未提供|未获取",value)) errors.add("调查主体应为"+name);
                } else if (!has("^(?:未|待|暂无|无数据|缺少|无法|不适用|资料不足|—|-)",value) && !materials.contains(value)) {
                    String expected=label.contains("行业")?industry:scope;
                    if (expected.isBlank() || !value.contains(expected) || has("实际业务|公开认知|推测为",value))
                        errors.add(label+"缺少对应依据，请使用登记原文或标待核实："+expected);
                }
            }
            var business=MAIN_BUSINESS.matcher(plain);
            while (business.find()) {
                String claim=business.group(1).strip();
                if (!claim.isBlank() && !scope.contains(claim) && !materials.contains(claim)
                        && !has("未|待|尚|不详|无法|缺少|暂无|不能|不明确",claim))
                    errors.add("主营业务没有对应证据，请区分登记经营范围与实际主营业务");
            }
            if (equity) {
                if (has("(穿透|图谱)权重.{0,45}(呈绝对控制|具有绝对控制|认定为绝对控制|估算.{0,5}%)|绝对控制.{0,20}权重",plain))
                    errors.add("穿透权重不能证明绝对控制或用于估算持股及表决权比例");
                if (has("风险评级.{0,10}高.{0,12}(因|由于).{0,30}(缺失|不足|未提供)|(?:因|由于).{0,30}(缺失|不足).{0,15}(判定|评为|定为)高",plain))
                    errors.add("缺少交易证据时应说明核查边界，不能据此定高风险");
            }
            if (has("与公开认知|根据企业名称推|依据企业名称推",plain))
                errors.add("不可用名称联想或公开认知替代工商证据");
        }
        if (equity && has("未触发红线条件|全部红线未触发",text) && has("无法(?:判断|评估|核查).{0,15}(?:红线|R\\d)|红线.{0,18}(?:未核实|无法核查|待核实)",text))
            errors.add("存在未能核查的红线，不能笼统宣称全部未触发");
        return List.copyOf(errors);
    }
}
