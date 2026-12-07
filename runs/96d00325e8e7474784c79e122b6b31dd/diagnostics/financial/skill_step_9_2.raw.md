```json
{
  "status": "completed",
  "summary": "已完成全部八个章节的财务分析报告生成。报告涵盖公司概况、盈利能力、资产质量、负债偿债能力、现金流、杜邦分析、财务预警及综合评价。关键发现：营收稳步增长（8,200万→10,000万），毛利率稳定在29.4%-30%，净现比1.15倍优秀，但偿债备付率<1.0警示；结合上游股权报告提示股权数据严重冲突（持股135%）及经营真实性材料缺失，整体评级为关注。2025年数据未审计，审计意见等字段缺失。",
  "evidence_refs": [
    "query_financial_data(report_period=2025)",
    "calculate_financial_indicators(report_period=2025)",
    "get_data_quality_summary(report_period=2025)",
    "upstream_results.equity"
  ]
}
```