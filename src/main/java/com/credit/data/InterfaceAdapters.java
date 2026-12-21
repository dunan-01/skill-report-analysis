package com.credit.data;
import com.credit.support.Support;
import static com.credit.support.Support.*;
import java.util.*;

/** 供应商Sheet2定义字段 → 技能材料包。原始值保留；汇总指标不得补造成明细。 */
public final class InterfaceAdapters {
    public static Map<String,Object> adapt(String name, Map<String,Object> raw, Request r, boolean mock, Map<String,Object> endpoint) {
        var out=map("raw_response",raw,"source_system",(mock || Boolean.TRUE.equals(raw.get("is_mock")))?"MOCK_"+name.toUpperCase(Locale.ROOT):name,
                "is_mock",mock || Boolean.TRUE.equals(raw.get("is_mock")),"scope_note","依据本次实际返回字段及接口配置定义；未返回字段不自动填0，文档默认值可能代表无数据，汇总指标不代替原始明细。",
                "field_descriptions",obj(endpoint.get("field_descriptions")));
        var unresolved=new ArrayList<Object>();
        var normalized=InterfaceContracts.normalize(raw,endpoint,unresolved);
        out.put("unresolved_fields",unresolved);
        var identity=map("company_id",r.companyId(),"company_name",r.name(),"identity_source","request_context");
        switch(name) {
            case "financial_info" -> {
                var catalog=obj(parse(resource("financial-field-catalog.json")));
                var aliases=obj(endpoint.get("financial_code_aliases"));
                var rows=new ArrayList<Object>();
                if(!(raw.get("rpList") instanceof List))throw new IllegalArgumentException("财报缺少rpList");
                for(Object report:arr(raw.get("rpList"))) {
                    var rp=obj(report);String date=str(rp.get("fnrptCodt"));
                    if(!date.matches("[0-9]{4}.*"))throw new IllegalArgumentException("财报截止日期格式待确认");
                    if(!(rp.get("fdList") instanceof List))throw new IllegalArgumentException("财报缺少fdList");
                    for(Object field:arr(rp.get("fdList"))) {
                        var f = obj(field);
                        String code = str(f.getOrDefault("idxCd", f.get("idx_cd"))).strip();
                        String canonical = str(aliases.getOrDefault(code, code));
                        var spec = obj(catalog.get(canonical));
                        Object amount = f.getOrDefault("idxNval", f.getOrDefault("idxNvaL", f.get("idx_nvaL")));
                        if(amount instanceof String v && !v.isBlank())amount=new java.math.BigDecimal(v);
                        if(amount!=null && !(amount instanceof Number))throw new IllegalArgumentException("财报金额无效");
                        Object audited=switch(str(rp.get("wthrAfrAudt"))) {case "0"->0;case "1"->1;default->null;};
                        rows.add(map("company_id",r.companyId(),"report_period",date.substring(0,4),
                                "statement_type",spec.getOrDefault("statement_type",rp.get("fnrptStmCl")),
                                "field_code",canonical,"field_name",spec.getOrDefault("field_name",code),"amount",amount,
                                "currency",mock?"CNY":endpoint.get("financial_currency"),"source_system",out.get("source_system"),
                                "source_record_id",name+":"+date+":"+code,"is_audited",audited,
                                "report_date",date,"supplier_field_code",code,"report_scope",rp.get("fnrptClbrCd"),"report_type",rp.get("fnrptTpcd")));
                    }
                }
                if (rows.stream().noneMatch(row -> !str(obj(row).get("field_code")).isBlank() && obj(row).get("amount") != null))
                    throw new IllegalArgumentException("财报缺少有效科目金额");
                if(!mock && !"CNY".equals(endpoint.get("financial_currency")))throw new IllegalArgumentException("真实财报币种/单位需配置并确认");
                if(!mock) {
                    Object scale=endpoint.getOrDefault("financial_amount_multiplier",1);
                    if(!(scale instanceof Number))throw new IllegalArgumentException("金额倍率须为数字");
                    for(Object row:rows) {var rr=obj(row);if(rr.get("amount")!=null && new java.math.BigDecimal(str(scale)).compareTo(java.math.BigDecimal.ONE)!=0)rr.put("amount",new java.math.BigDecimal(str(rr.get("amount"))).multiply(new java.math.BigDecimal(str(scale))));}
                }
                out.put("company",identity);out.put("records",rows);
            }
            case "element_business" -> {
                var customer=new LinkedHashMap<>(identity);
                customer.put("company_name",normalized.get("employerName")==null?r.name():normalized.get("employerName"));
                customer.put("identity_source",normalized.get("employerName")==null?"request_context":"element_business.employerName");
                for(var f:map("industry_name","industry","industry_code_prefix","pre_industry_code","industry_code_prefix3","pre3_industry_code","legal_representative","frname","registration_date","esdate","established_months","esMonths","registered_address","dom").entrySet())
                    if(normalized.containsKey(str(f.getValue())))customer.put(f.getKey(),normalized.get(str(f.getValue())));
                out.put("customer_info",customer);out.put("business_registration",normalized);
            }
            case "element_graph" -> {
                var parties=new ArrayList<Object>();var nodes=new ArrayList<Object>();nodes.add(identity);
                var names=new LinkedHashSet<String>();
                for(String k:List.of("rel_ent_names_lv1","rel_ent_names_lv2","rel_ent_names"))for(Object value:arr(normalized.get(k))) {
                    if(!(value instanceof String)||str(value).isBlank())throw new IllegalArgumentException("关联企业名称无效");names.add(str(value));
                }
                int i=0;for(String value:names) {
                    var party=map("name",value,"company_name",value,"id","relation-clue-"+(++i),"relationship","图谱关联名称线索，具体关系需结合实际返回核实","source",out.get("source_system"));
                    parties.add(party);nodes.add(party);
                }
                var graph=map("nodes",nodes,"edges",List.of(),"scope_note","名称集合、穿透权重与风险标志按接口实际返回保留；穿透权重不是单条直接持股边，未补造股权路径。",
                    "weighted_investments",normalized.get("investLt20List"),"weighted_shareholders",normalized.get("shareHoldLt20List"),
                    "related_enterprises_ge20",normalized.get("relateLt20List"));
                out.put("equity_graph",graph);out.put("related_parties",parties);out.put("graph_metrics",normalized);
            }
            case "pboc_fund_flow" -> {
                out.put("fund_flow_metrics",normalized);out.put("transactions",List.of());out.put("transactions_provided",false);
                out.put("scope_note","Sheet2定义授权账户、收入、支出、余额、增长率等资金流汇总指标；未提供逐笔交易流水，不能把空明细数组视为已验证无交易。金额按接口人民币口径，比例保留返回数值。" );
            }
            case "internal_related_legal" -> {
                out.put("internal_related_legal_metrics",normalized);out.put("related_legal_entities",List.of());
                out.put("related_legal_flags",map("enterprise_in_internal_related_list",normalized.get("sup_in_hxb_related_list"),"natural_person_in_internal_related_list",normalized.get("hxb_relation_list_natPersonRel")));
                out.put("scope_note","Sheet2定义的是企业/自然人是否命中行内关联名单的整数标志，不是名单明细；自然人字段按文档1是0否，企业标志枚举文档未写明时不猜测。" );
            }
            case "fahai_litigation" -> {
                out.put("litigation_metrics",normalized);
                out.put("scope_note","案件统计、判决文书及四类案件信息列表按实际返回保留；列表条目子字段未在Sheet2定义，不补造，不据局部零值推断全范围无涉诉。" );
            }
            case "invoice_original" -> {
                out.put("invoice_metrics",normalized);
                out.put("scope_note","按Sheet2保留开票、购销金额、对手和同比环比指标；文档声明的-1默认占位规范化为null并保留原值。合法负增长率及负利润原样保留，不统一当成缺失。" );
            }
            default -> throw new IllegalArgumentException("未知接口适配器");
        }
        return out;
    }
}
