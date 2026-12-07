

```json
{
  "status": "completed",
  "summary": "数据来源：信贷系统财务数据接口（MOCK_CREDIT_SYSTEM_API，模拟数据），覆盖2022-2025共4个完整年度三表（资产负债表、利润表、现金流量表）。2022-2024年字段标记为已审计，2025年未审计。审计意见类型、会计政策变更、合并范围变化、重大会计估计变更等字段未在当前数据库映射中提供，标注为待核实。附注及行业基准数据未接入。数据完整性为部分缺失（审计意见、附注等核心资料未接入），继续分析但降低置信度。",
  "evidence_refs": [
    "query_financial_data(report_period=2025)",
    "get_data_quality_summary(report_period=2025)"
  ]
}
```