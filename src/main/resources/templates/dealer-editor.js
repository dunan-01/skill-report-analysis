(() => {
  const host = document.currentScript.parentElement;
  const root = host.attachShadow({mode:'open'});
  root.append(host.querySelector('template').content.cloneNode(true));
  const $ = selector => root.querySelector(selector);
  const make = (tag, text, cls) => {
    const el = document.createElement(tag);
    if (text != null) el.textContent = text;
    if (cls) el.className = cls;
    return el;
  };
  const sources = {ai:['AI生成','#2a4cd7'],tp:['三方数据','#0e8fa8'],sy:['系统取值','#738197'],hm:['人工填写','#c9a227']};
  const fields = /*DEALER_FIELDS*/{};
  const chapters = [], controls = [], named = {}, logs = [];
  let current, container;
  function chapter(title, short = title) {
    const number = '一二三四五六七八'[chapters.length];
    const section = make('section'), btn = make('button',number+'　'+short);
    const badge = make('em');
    section.append(make('h2',number+'、'+title));
    $('#body').append(section);
    btn.append(badge);
    $('#chapters').append(btn);
    current = {section,btn,badge,title};
    chapters.push(current);
    btn.onclick = () => { if(section===chapters[0].section){paper.scrollTop=0;return;} $('main').scrollTop += section.getBoundingClientRect().top - $('main').getBoundingClientRect().top; };
    container = section;
  }
  function heading(title) {
    container = current.section;
    container.append(make('h3',title));
  }
  function fold(title) {
    container = make('details');
    container.append(make('summary',title));
    current.section.append(container);
    container.ontoggle = fit;
  }
  function dot(source) {
    const d=make('i',null,'dot');
    d.style.setProperty('--source',sources[source][1]);
    d.title=sources[source][0]+' · 模拟';
    return d;
  }
  function control(box, label, value, source, locked=false, id='') {
    const input=make('textarea');
    input.rows=1;
    input.value=value;
    input.readOnly=locked;
    input.placeholder='待补录';
    input.setAttribute('aria-label',label);
    input.title=label+' · '+sources[source][0]+(locked?' · 只读':'');
    box.append(input);
    const field={box,label,input,value,source,locked,chapter:current};
    if(id) named[id]=field;
    controls.push(field);
    input.oninput=()=>resize(input);
    input.onblur=()=>edit(field);
    input.onkeydown=e=>{
      if(e.key==='Escape'){input.value=field.value;input.blur();resize(input);}
      if(e.key==='Enter'&&!e.shiftKey&&!e.isComposing){e.preventDefault();input.blur();}
    };
    return field;
  }
  function row(key,value='',source='hm',locked=false,id=''){
    const el=make('label',null,'row'), meta=make('span',null,'meta');
    el.append(make('span',key,'key'));
    control(el,key,value,source,locked,id);
    meta.append(dot(source));
    if(locked) meta.append(make('i',null,'lock'));
    el.append(meta);
    container.append(el);
  }
  function use(keys) {
    for(const id of keys.split(' ')){
      const [label,source,locked,value]=fields[id];
      row(label,value,source,locked,id);
    }
  }
  function table(title, headers, rows, source='tp') {
    const wrap=make('div',null,'scroll'), grid=make('table');
    grid.setAttribute('aria-label',title);
    const head=grid.createTHead().insertRow(), body=grid.createTBody();
    headers.forEach(label=>head.append(make('th',label)));
    rows.forEach(([key,...values])=>{
      const tr=body.insertRow();
      tr.append(make('th',key));
      values.forEach((v,i)=>{
        const cell=tr.insertCell();
        control(cell,title+' · '+key+' · '+headers[i+1],String(v),source);
        cell.append(dot(source));
      });
    });
    wrap.append(grid);
    container.append(make('h4',title),wrap);
  }
  function checks(person) {
    row(person+'征信不良记录','无','tp');
    row('查询日期','2026-06-30','sy');
    row('不良记录产生原因','不适用');
    row('是否有不良嗜好','否');
    row('是否存在民间借贷及金额','否，0 万元');
    row('司法查询不良记录','无','tp');
    row('工商查询不良记录','无','tp');
  }
  chapter('企业基本信息');
  heading('（一）基本情况');
  use('ent_name uscc paid_capital reg_capital found_date biz_addr reg_addr staff_cnt legal_rep');
  table('股东情况',['序号','名称','出资比例','与借款人关系'],[[1,'陈志明','60%','实际控制人'],[2,'李慧芬','25%','实控人配偶'],[3,'广州某投资有限公司','15%','参股股东']]);
  use('history invtr_change_freq equity_transfer_freq decision_body decision_mech cr_bad judicial_bad bizrec_bad p2p_borrow');
  row('民间借贷金额','0 万元');
  heading('（二）实际控制人情况');
  use('ctrl_owner');row('性别','男');use('owner_idno');
  row('移动电话','138****3017');row('常住地址','广州市天河区');row('是否法定代表人','是');
  use('owner_years owner_basis owner_career owner_cr_bad');row('查询日期','2026-06-30');row('不良记录产生原因','不适用');
  use('owner_habits');row('是否存在民间借贷及金额','否，0 万元');row('司法查询不良记录','无','tp');row('工商查询不良记录','无','tp');
  fold('实际经营者配偶信息');
  row('姓名','李慧芬');row('身份证号','4401**********6021');row('移动电话','138****6021');checks('配偶');
  row('房地产等重资产经营','否');row('小额贷款、担保等类金融经营','否');
  fold('家庭资产负债情况');
  row('家庭资产合计','4,200 万元');row('主要资产明细','房产 1,860 万元，股权及其他资产 2,340 万元');
  row('家庭负债合计','1,000 万元');row('主要负债明细','住房按揭 800 万元，其他借款 200 万元');
  fold('（三）法定代表人情况 · 同实际控制人可免填');
  row('姓名','陈志明');row('性别','男');row('身份证号','4401**********3017');row('移动电话','138****3017');row('常住地址','广州市天河区');
  heading('（四）关联企业情况');
  table('关联企业名称',['序号','关联公司名称','关联关系','控股比例','经营及管理联系','影响力'],[[1,'广州某汽车服务公司','同一实控人','100%','售后协作','一般'],[2,'广州某汽车配件公司','同一实控人','65%','供应配件','一般'],[3,'广东某投资公司','参股','15%','独立经营','较低']]);
  table('主要财务指标（万元）',['序号','关联公司名称','主营业务','资产总额','负债总额','营业收入'],[[1,'广州某汽车服务公司','汽车服务',1950,650,3200],[2,'广州某汽车配件公司','配件销售',2100,960,2980],[3,'广东某投资公司','投资管理',5800,2100,480]]);
  table('关联交易金额',['序号','关联交易企业','近一年金额（万元）','交易原因'],[[1,'广州某汽车配件公司',860,'采购配件'],[2,'广州某汽车服务公司',120,'提供维修服务']]);
  row('经营、财务及信用状况','三家企业正常经营，未见逾期。关联采购定价仍需核对比价单。','ai');
  heading('（五）风险信息排查情况');
  container.append(make('p','排查申请人、实控人及配偶、法定代表人。单项超过 10 条须详细说明授信影响。','hint'));
  table('风险排查',['必查项目','查询条数','重大问题'],['被诉信息','被执行人信息','失信被执行人信息','司法协助信息','环保处罚信息','行政处罚信息','负面舆情信息','申请人与集团在我行系统预警信息','担保圈 / 风险传染链条信息'].map((k,i)=>[k,i===0?1:0,'否']));
  row('授信安全影响说明','一宗合同纠纷已结案，未发现重大授信影响。','ai');

  chapter('经营情况');
  heading('（一）经营概况');
  use('biz_years sales_type sales_model vehicle_types agency_validity');
  row('销售车类型','新能源车');row('自动续期条款','否');use('has_aftersales');row('售后服务收入占比','12.3%');
  use('has_usedcar');row('二手车业务占比','3.2%');use('premises');row('建店融资及余额','无');row('监管场地条件','展厅、库区分离，支持驻场监管与车辆盘点。');
  use('has_sub_depot');row('二库地址','不适用');use('has_sub_dealer');row('二网地址','广州增城、从化');row('二网合作模式','门店统一结算，二网协助展示与交付。');use('competition');
  heading('（二）经营指标');
  table('1．近 3 年整车销售情况',['时间','厂家任务（台）','实际提车（台）','实际销量（台）','销售收入（万元）','平均存销比'],[[2023,1500,1380,1352,19860,1.6],[2024,1800,1520,1498,20720,2.1],[2025,2000,1610,1586,19350,2.8]]);
  const metrics=['核心指标','2026 年 6 月','2023 年','2024 年','同比变化','2025 年','同比变化'];
  table('（1）乘用车核心指标（万元）',metrics,[
    ['整车销售收入',9800,19860,20720,'4.3%',19350,'-6.6%'],['整车销售毛利率','3.2%','4.2%','3.8%','-0.4个百分点','3.1%','-0.7个百分点'],
    ['售后服务收入',1480,2200,2540,'15.5%',2860,'12.6%'],['增值业务收入',595,860,980,'14.0%',1120,'14.3%'],
    ['综合毛利率','8.5%','8.9%','8.7%','-0.2个百分点','8.4%','-0.3个百分点'],['整车库存数量（台）',392,216,271,'25.5%',370,'36.5%'],
    ['整车库存金额',6720,5980,6240,'4.3%',6520,'4.5%'],['库存周转天数',109,102,103,'1.0%',111,'7.8%'],['主机厂返利',192,320,350,'9.4%',380,'8.6%']]);
  use('oem_rebate inv_sales_ratio vehicle_gm blended_gm');
  row('利润构成与维保能力','进销差价约 1.1%，返利占利润总额约 74%。售后毛利占综合毛利约 38%，具备三电维保资质。精品装潢、金融保险返佣收入分别占营收 2.8%、2.0%。','ai');
  fold('（2）商用车核心指标 · 本案例不适用');
  table('商用车（万元）',metrics,['整车销售收入','整车销售毛利率','配件及服务收入','配件及服务毛利','期末库存（台）','期末库存金额','下游应收账款余额','前五大客户集中度','客户按揭 / 融资租赁比例'].map(k=>[k,...Array(6).fill('—')]),'hm');
  row('新能源商用车运营场景、政企采购占比及路权补贴','不适用');
  heading('2．客户分析');
  row('主要客户','个人购车 92%，企业客户 8%');row('结算方式','全款、按揭及厂家金融分期');row('账期情况','零售现结，企业客户 30 天');
  row('前五大客户占比','6.2%');row('集中度风险','低','ai');row('依赖程度','可替代','ai');
  heading('（三）公司治理情况');use('owner_strategy group_mgmt');

  chapter('财务情况');
  heading('（一）主要财务数据');
  table('1．近三年及近期财务数据简表（万元）',['项目','2023 年','2024 年','2025 年','2026 年 6 月'],[
    ['1 总资产',16850,17920,18640,19200],['1.1 流动资产',12640,13380,13920,14400],['货币资金',1520,1680,1860,1900],
    ['应收账款',1080,1180,1240,1310],['预付账款',1860,2100,2250,2380],['其他应收款',510,580,620,640],['存货',5980,6240,6520,6720],
    ['1.2 长期投资',540,620,620,620],['1.3 固定资产净值',2730,2880,2980,3000],['1.4 在建工程',0,0,140,200],
    ['2 负债总额',12980,13640,14180,14550],['2.1 流动负债',11980,12540,13060,13450],['短期借款',4800,5100,5400,5600],
    ['应付票据',2800,3100,3200,3300],['应付账款',2540,2720,2860,2930],['2.2 长期借款',1000,1100,1120,1100],
    ['3 所有者权益',3870,4280,4460,4650],['实收资本',3000,3000,3000,3000],['4 营业收入',22920,24240,23330,11875],['5 营业利润',405,456,506,252],
    ['6 投资收益',6,8,10,5],['7 利润总额',416,459,515,253],['8 净利润',312,344,386,190],
    ['9 经营活动现金流入量',25100,26680,26410,13150],['10 经营活动现金净流量',860,420,1180,580],
    ['11 投资活动现金净流量',-620,-380,-450,-210],['12 筹资活动现金净流量',-180,120,-550,-330]]);
  fold('重点科目分析 · 12 项');
  container.append(make('p','重点核查占比超过 10% 或与上期相比变化超过 20% 的科目。','hint'));
  for(const [label,text] of Object.entries({
    "货币资金（质押 / 冻结）": "2024 年末 1, 680 万元 → 2025 年末 1, 860 万元（+10.7%，占总资产 10.0%，超过 10% 占比阈值）。\n其中承兑保证金 1, 240 万元（占 66.7%），系开立银行承兑汇票 3, 200 万元缴存，已质押冻结、不可自由动用；可自由动用 620 万元。无司法冻结。\n与短期借款 5, 400 万元并存构成“存贷双高”，红线 D6 列待核实，已写入放款前提。",
    "短期投资": "2024 年末、2025 年末均为 0，未持有交易性金融资产、银行理财等短期投资。\n已核对科目余额表与银行流水，无未入账理财；后续如新增，须补理财合同与质押查询。",
    "应收账款（前五名）": "2024 年末 1, 180 万元 → 2025 年末 1, 240 万元（+5.1%），周转 19 天。\n账龄：1 年以内 1, 190 万元（96%）、1–2 年 37 万元（3%）、2 年以上 13 万元（1%）。\n前五名：①广汽埃安新能源汽车股份有限公司｜厂家返利及提车结算｜3 个月｜可收回｜非关联｜按 5% 计提坏账 28 万元｜未质押；\n②广州xx汽车服务有限公司｜配件销售｜6 个月｜可收回｜关联方（同一实控人 100%）｜按 5% 计提｜未质押；\n③广州xx汽车配件有限公司｜维修服务｜4 个月｜可收回｜关联方（65%）｜按 5% 计提｜未质押；\n④广东某出行服务有限公司｜网约车整车采购｜8 个月｜部分存疑，已按 50% 计提｜非关联｜未质押；\n⑤某个人购车客户｜整车零售分期｜1 个月内｜可收回｜非关联｜账期短未计提｜未质押。\n变化原因：二网回款滞后使 1–2 年账龄略增；未办理应收账款质押。",
    "其他应收款（前五名）": "2024 年末 580 万元 → 2025 年末 620 万元（+6.9%）。\n账龄：1 年以内 520 万元（83.9%）、1–2 年 80 万元（12.9%）、2 年以上 20 万元（3.2%）。\n前五名：①广汽埃安新能源汽车股份有限公司｜建店及厂家保证金｜12 个月｜授权期内可收回｜非关联｜按 5% 计提｜未质押；\n②广州xx汽车服务有限公司｜代垫配件款｜9 个月｜可收回｜关联方｜按 5% 计提｜未质押；\n③广州xx汽车配件有限公司｜代垫维修款｜7 个月｜可收回｜关联方｜按 5% 计提｜未质押；\n④经营场所出租方｜租赁押金｜36 个月｜租期至 2031 年可收回｜非关联｜未计提｜未质押；\n⑤员工备用金｜日常经营备用｜1 个月内｜可收回｜非关联｜未计提｜未质押。\n变化原因：厂家保证金随提车量增加 40 万元；关联方代垫款清理及时，无异常资金占用。",
    "存货": "2024 年末 6, 240 万元 → 2025 年末 6, 520 万元（+4.5%，占总资产 35.0%）；周转 111 天，平均存销比 2.8 高于 1.5 健康线。\n明细：整车 6, 180 万元（AION Y Plus 约 3, 400 万元 / 116 台、AION S MAX 约 2, 180 万元 / 67 台、AION V Plus 约 600 万元 / 18 台），配件 340 万元。\n保管良好，存放本部展厅与售后车间；已投保财产一切险、保额覆盖购置价、第一受益人为我行；合格证由我行监管并有厂家回购承诺。\n库龄 90 天以上占 34%（约 2, 217 万元），存在积压；近半年终端成交价下跌 6.8%，已计入押品折率与单车毛利测算。除合格证监管外未质押给他行。",
    "债权投资与股权投资": "长期投资 2024 年末、2025 年末均为 620 万元，无重大变动。\n债权投资 0：未持有债券、信托计划等债权类投资。\n股权投资：持有广东xx投资有限公司 15% 股权，账面 620 万元；2025 年取得投资收益 10 万元（同比 +25%）。\n经工商股权出质登记查询，上述股权未质押、未冻结。",
    "固定资产": "固定资产净值 2024 年末 2, 880 万元 → 2025 年末 2, 980 万元（+3.5%）。\n构成：租地自建展厅及售后车间原值 2, 400 万元、净值 1, 860 万元、成新率 78%（建于租赁土地，无独立产权、不可抵押）；维修检测设备 62 台（净值 520 万元、成新率 61%）；办公电子设备 180 台（净值 140 万元）；运输车辆 18 台（净值 120 万元）。\n全部正常运转，无灭失、损毁、长期闲置；公司名下固定资产未设定抵押。\n本笔授信抵押物为实控人个人名下房产 2 套（评估 1, 860 万元，其中 1 套已为他行贷款抵押），非公司固定资产。",
    "在建工程": "2024 年末 0 → 2025 年末 140 万元（新增，占总资产 0.8%，因涉及后续资金安排列为重点）。\n项目：售后车间三电维修工位扩建，预算 260 万元，已完成投资 140 万元（53.8%），工程进度约 60%，截至 2026 年 6 月累计投入 200 万元，预计 9 月完工。\n后续资金 60 万元由经营现金流自筹，无外部融资、不存在资金缺口；未设定抵押。\n若延期将影响三电维保资质延续与售后收入，已列入贷后跟踪。",
    "无形及递延资产": "无形及递延资产 2024 年末 940 万元 → 2025 年末 980 万元（+4.3%）。\n构成：厂家 DMS 系统与三电维保软件许可 180 万元；展厅及车间装修长期待摊费用 800 万元（按租期摊余至 2031 年）。\n公司无自有土地使用权，经营场所为租赁（年租金 320 万元、租期至 2031 年），故不存在土地抵押或变现能力问题；租赁物业无权属争议。",
    "应付账款（前五名）": "2024 年末 2, 720 万元 → 2025 年末 2, 860 万元（+5.1%，占总负债 20.2%），周转 49 天。\n账龄：1 年以内 2, 780 万元（97.2%）、1–2 年 60 万元（2.1%）、2 年以上 20 万元（0.7%）。\n前五名：①广汽埃安新能源汽车股份有限公司｜整车提车款｜1 个月内｜按厂家结算周期滚动支付｜资金来源为销售回款｜非关联（核心企业）；\n②广州xx汽车配件有限公司｜配件采购｜2 个月｜次月结算｜销售回款｜关联方（65%）；\n③广州XX汽车服务有限公司｜配件采购｜2 个月｜次月结算｜销售回款｜关联方（100%）；\n④某整车物流公司｜运输费｜1 个月｜月结｜销售回款｜非关联；\n⑤某广告服务商｜市场推广费｜3 个月｜按合同季结｜销售回款｜非关联。\n关联方应付款合计约 980 万元（占 34.3%），与关联采购 860 万元基本匹配，无异常占款。",
    "其他应付款（前五名）": "2024 年末 580 万元 → 2025 年末 640 万元（+10.3%）。\n账龄：1 年以内 560 万元（87.5%）、1–2 年 60 万元（9.4%）、2 年以上 20 万元（3.1%）。\n前五名：①广汽XX新能源汽车股份有限公司｜返利暂挂及保证金｜6 个月｜按返利结算单冲抵提车款｜资金来源为返利结算｜非关联；\n②广州xx汽车服务有限公司｜关联方往来款｜9 个月｜协商清偿｜销售回款｜关联方；\n③员工绩效奖金池｜年终计提｜3 个月｜2026-Q1 发放｜经营现金流｜非关联；\n④客户整车订金｜预订款｜1 个月内｜交付后转收入｜非关联；\n⑤二网网点押金代收｜合作押金｜12 个月｜租期结束退还｜非关联。\n关联方其他应付款 220 万元（占 34.4%），无大额异常往来。",
    "收入、利润与现金流趋势": "2025 年营收同比下降 3.8%，净利润同比增长 12.2%，主要受售后及增值业务增长影响。经营净现金流从 420 万元升至 1,180 万元，投资及筹资活动净流出合计 1,000 万元。2026 年上半年经营净流入 580 万元，仍需关注库存占款。"
})) row(label,text,'ai');
  heading('2．主要财务指标分析');
  use('debt_ratio current_ratio quick_ratio net_margin int_cover inv_days ar_days');row('预付账款周转天数','37 天','ai');use('ap_days');
  heading('（二）销售收入确认情况');use('audit_opinion');
  table('1．银行流水核实情况（万元）',['行别','账户名称','流水周期','货款回笼','折合年收入'],[['A 银行','基本户','2025 年',16950,15000],['B 银行','一般户','2025 年',9412.9,8330],['合计','—','全年',26362.9,23330]]);
  use('bank_stmt_check');
  table('2．纳税证明核实情况（万元）',['纳税期间','纳税金额','折合年收入'],[['2025 年 1–12 月',384,22860]]);
  use('tax_check');
  table('其他结算方式分析',['结算方式','金额（万元）','计算周期','折合年收入'],[['银行承兑汇票',0,'2025 年',0],['其他结算方式收入',0,'2025 年',0]]);
  use('confirmed_revenue');row('3．其他方式核实情况','抽查进销存台账、交车单与记账凭证，二网部分终端销售发票仍待补充。','ai');

  chapter('与金融机构合作情况','金融机构合作');
  row('截止日期','2026-06-30','sy');
  heading('（一）已合作金融机构及已有授信情况');
  table('授信明细（万元）',['序号','金融机构','授信额度','用信金额','品种','起始日','到期日','担保方式','五级分类'],[
    [1,'A 银行',4000,2400,'流贷','2026-06-01','2027-06-01','实控人保证','正常'],
    [2,'B 银行',3600,1800,'银行承兑汇票','2025-12-01','2026-12-01','保证金','正常'],
    [3,'C 银行',2000,1200,'流贷','2026-03-01','2027-03-01','房产抵押','正常']]);
  use('credit_total drawn_total npl_class');row('信用报告显示金额','授信 9,600 万元，用信 5,400 万元','tp');row('不相符原因','一致');
  heading('（二）对外担保情况');use('ext_guarantee');
  table('担保明细（万元）',['序号','金融机构','担保金额','余额','被担保人','品种','起始日','到期日','五级分类'],[[1,'—',0,0,'—','—','—','—','—'],[2,...Array(8).fill('—')],[3,...Array(8).fill('—')]]);
  row('合计','担保金额 0 万元，余额 0 万元');row('信用报告显示金额','0 万元','tp');row('不相符原因','一致');
  chapter('担保人情况');
  use('guarantee_type collateral_value guarantor_capacity');
  for(const [name,gender,tail] of [['陈志明','男','3017'],['李慧芬','女','6021']]){
    fold('担保人信息 · '+name);row('姓名',name);row('性别',gender);row('身份证号','4401**********'+tail);row('移动电话','138****'+tail);row('常住地址','广州市天河区');checks('担保人');
  }
  chapter('项目级调研内容','项目调研');
  heading('项目基本情况');use('core_ent_name market_share core_ent_coop oem_rec_limit');
  row('厂家销售计划','年计划 2,000 台，月度按订单及交付进度调整。');use('collateral_custody custodian');
  row('项目风控措施','逐车核对车架号及合格证，由监管方定期盘库。销售回款进入指定账户，赎车前核实到账。','ai');
  heading('融资车辆情况');use('financed_models financed_model_price price_volatility special_vehicle collateral_insurance disposal_channel');
  row('其他批复要求的调研内容','补充品牌授权续期材料。');
  chapter('授信额度测算','额度测算');
  use('loan_purpose fund_holder own_funds other_wc sales_growth wc_need wc_loan_need repayment');
  row('测算说明','按本次模拟测算，营运资金需求 9,109 万元，扣除自有资金 3,200 万元及其他渠道资金 1,800 万元后，缺口为 4,109 万元。','ai');
  chapter('调查结论');
  heading('经营机构调查结论');use('pre_rating credit_advice');
  row('建议授信额度','3,600 万元','ai',false,'amount');
  row('授信期限','1 年','ai',false,'term');
  row('授信使用方式','分次提用','hm',false,'draw');
  row('业务品种','流动资金贷款','hm',false,'product');
  row('业务金额','3,600 万元','hm',false,'productAmount');
  row('业务期限','12 个月','hm',false,'duration');
  row('执行利率','1 年期 LPR 加 60 个基点','hm',false,'rate');
  row('还本付息方式','按月付息、到期还本','hm',false,'pay');
  row('支付方式','受托支付','hm',false,'payment');
  const opinion=make('p',null,'opinion');
  container.append(make('h4','经营机构调查意见 · 根据上述字段汇总'),opinion);
  row('补充意见','提用前核对车辆清单、合格证及品牌授权有效期。','ai');
  use('pre_drawdown_cond');

  const trace=$('#trace'), history=$('#records'), paper=$('main'), shell=$('.shell');
  let pending=null, nextIndex=-1, preview=false;
  function resize(input){
    if(!input.offsetWidth) return;
    input.style.height='auto';
    input.style.height=(input.scrollHeight+2)+'px';
  }
  function fit(){
    const visible=controls.filter(f=>f.input.offsetWidth);
    visible.forEach(f=>f.input.style.height='auto');
    const sizes=visible.map(f=>f.input.scrollHeight+2);
    visible.forEach((f,i)=>f.input.style.height=sizes[i]+'px');
    highlight();
  }
  function highlight(){
    const active=chapters.filter(c=>c.section.getBoundingClientRect().top<=paper.getBoundingClientRect().top+56).pop()||chapters[0];
    chapters.forEach(c=>c.btn.classList.toggle('active',c===active));
  }
  function refresh(){
    const missing=controls.filter(f=>!f.value);
    $('#count').textContent='全篇 '+controls.length+' 项';
    $('#pending').textContent=missing.length?'待补录 '+missing.length+' 项':'已全部填写';
    $('#next').hidden=!missing.length;
    $('#history').textContent='修改记录汇总'+(logs.length?' ('+logs.length+')':'');
    chapters.forEach(c=>c.badge.textContent=missing.filter(f=>f.chapter===c).length||'');
    $('#rating').replaceChildren(make('b',named.pre_rating.value),make('span',named.credit_advice.value||'待补录'));
    const v=key=>named[key].value||'〔待补录〕';
    opinion.textContent=`${v('credit_advice')}。申请人${v('ent_name')}，一般授信人民币${v('amount')}，授信期限${v('term')}，${v('draw')}。业务品种为${v('product')}，金额${v('productAmount')}，期限${v('duration')}，利率按${v('rate')}执行。${v('pay')}，采用${v('payment')}方式，用于${v('loan_purpose')}。担保方式为${v('guarantee_type')}。`;
    const advice=$('#advice');advice.replaceChildren();
    for(const key of ['amount','term','guarantee_type','loan_purpose']){
      const f=named[key], el=make('div');
      el.append(make('small',f.label),make('span',f.value||'待补录'));
      advice.append(el);
    }
  }
  function commit(field,value){
    field.value=value;
    field.input.value=value;
    field.box.classList.add('changed');
    const meta=field.box.querySelector('.meta');
    if(meta&&!meta.querySelector('span')) meta.append(make('span','已改'));
    refresh();resize(field.input);
  }
  function edit(f){
    const value=f.input.value.trim();
    if(preview||f.locked||value===f.value){ f.input.value=f.value;return; }
    if(!f.value){commit(f,value);return;}
    pending={field:f,value};
    $('#fieldName').textContent=f.chapter.title+' · '+f.label;
    $('#diff').replaceChildren(make('p','原值　'+f.value),make('p','新值　'+(value||'清空，待补录')));
    trace.querySelector('form').reset();
    $('#reason').setCustomValidity('');
    trace.showModal();
    $('#reason').focus();
  }
  $('#cancel').onclick=()=>trace.close();
  trace.onclose=()=>{
    if(pending){
      const f=pending.field;
      f.input.value=f.value;resize(f.input);pending=null;
    }
  };
  $('#reason').oninput=()=>$('#reason').setCustomValidity('');
  trace.querySelector('form').onsubmit=e=>{
    e.preventDefault();
    const reason=$('#reason').value.trim();
    if(!reason){$('#reason').setCustomValidity('请填写修改原因');$('#reason').reportValidity();return;}
    const {field,value}=pending;
    logs.unshift({title:field.chapter.title+' · '+field.label,old:field.value,value,reason,
      files:Array.from($('#proof').files,f=>f.name),time:new Date().toLocaleString('zh-CN')});
    pending=null;
    commit(field,value);
    trace.close();
  };
  $('#history').onclick=()=>{
    const box=$('#changes');box.replaceChildren();
    if(!logs.length) box.append(make('p','暂无修改记录。空白字段首次补录无需留痕。'));
    for(const log of logs) box.append(make('b',log.title),make('p',log.time+'\n'+log.old+' → '+(log.value||'待补录')+'\n修改原因　'+log.reason+(log.files.length?'\n证明材料　'+log.files.join('、'):'')));
    history.showModal();
  };
  $('#close').onclick=()=>history.close();
  $('#next').onclick=()=>{
    nextIndex=controls.findIndex((f,i)=>i>nextIndex&&!f.value);
    if(nextIndex<0)nextIndex=controls.findIndex(f=>!f.value);
    const f=controls[nextIndex];if(!f)return;
    const details=f.input.closest('details');if(details)details.open=true;
    fit();f.input.focus({preventScroll:true});
    paper.scrollTop+=f.input.getBoundingClientRect().top-paper.getBoundingClientRect().top-90;
  };
  $('#dots').onclick=()=>$('#dots').setAttribute('aria-pressed',String(!shell.classList.toggle('clean')));
  let expanded=[];
  $('#preview').onclick=()=>{
    preview=!preview;
    shell.classList.toggle('preview',preview);
    $('#preview').textContent=preview?'返回编辑':'报告预览';
    const details=[...root.querySelectorAll('details')];
    if(preview)expanded=details.filter(d=>d.open);
    details.forEach(d=>d.open=preview||expanded.includes(d));
    controls.forEach(f=>f.input.readOnly=preview||f.locked);
    fit();paper.scrollTop=0;
  };
  for(const [source,[name]] of Object.entries(sources)){
    const line=make('div');
    line.append(dot(source),make('span',name),make('b',controls.filter(f=>f.source===source).length+' 项'));
    $('#distribution').append(line);
  }
  paper.onscroll=highlight;
  let width=0;
  new ResizeObserver(()=>{
    if(paper.clientWidth!==width){width=paper.clientWidth;fit();}
  }).observe(paper);
  refresh();fit();
})();
