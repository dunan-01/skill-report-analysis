

{"status":"completed","summary":"步骤3检测点构建完成。基于现有数据构建2个可执行的检测点：1）资金行为模式检测——验证目标：交易对手方分布及自循环嫌疑，数据源：模拟结构化交易记录（对手方名称/金额/用途）对工商逻辑判断，判断标准：对手方数量及关联方资金占比；2）交易流水充分性检测——验证目标：月均流水笔数及金额是否匹配行业基准，数据源：模拟结构化交易记录对cross-validation-matrix.md行业基准，判断标准：月均流水笔数≥4笔、月度金额波动<50%。其余维度因图片/报表/征信缺失无法构建，标注为“待核实”。","evidence_refs":["query_skill_data","references/cross-validation-matrix.md","references/fraud-patterns.md"]}