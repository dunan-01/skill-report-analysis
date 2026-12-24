# 尽调数字员工工作台

[打开本机工作台](http://127.0.0.1:8000/) · [首次部署](#快速开始) · [任务状态与续跑](#任务状态与续跑) · [调查执行流程](#调查执行流程) · [开发与测试](#开发与测试)

服务已启动时直接打开工作台，无需重复运行启动脚本。首次体验可在默认 Mock 环境填写企业 ID `DEMO001`、财报年度 `2025`、调查场景和操作人，点击 **开始调查**。所有新调查均调用模型，请先配置 `LLM_*`。

本项目是 Java 17 单体应用。JDK HttpServer 同时提供原生 JavaScript 工作台和 HTTP API。每次调查由后台任务驱动 9 个技能、14 个准备或分析阶段，保留 70 项 Skill 检查要求，支持实时进度、报告预览、D1–D7 红线复核、只读问答和 PDF 导出。

网页、HTTP API 和 CLI 统一运行 AgentScope 智能体分析。服务端 `DATA_PROVIDER_MODE` 仅决定业务数据来源，默认 `mock` 加载模拟数据，`real` 查询真实接口。两者都需要模型。详见[真实业务数据接口](#真实业务数据接口)。

## 当前能力与边界

- 支持 Java 17；构建脚本、Maven 配置和测试脚本均以 Java 17 为目标。
- 内网存在兼容模型接口时，可以执行完整智能体调查，无需访问公网。
- 历史离线预览记录保留原标记，仅供查看，不能续跑。新请求显式传入 `offline` 会被拒绝。
- 默认使用打包的 `mock/interfaces/*.json`，按七个共享接口的 `request`/`response` 模拟响应组装各技能材料。现已支持配置真实业务接口；须完成接口地址、鉴权和字段适配才能查询内网数据。仅输入真实企业名称不会自动接通外部数据库。
- 用户材料目前仅支持不超过 10000 字的文本。尚未实现 PDF、Word、Excel、图片上传与解析；把文件放进目录不会自动读取。
- 默认监听 `127.0.0.1`；可通过 `--host` 或 `SERVER_HOST` 配置内网监听，通过 `PUBLIC_BASE_URL` 配置信贷系统浏览器可访问的工作台地址。
- 默认最多 2 个完整调查任务并发（不超过模型并发上限），任务内部按依赖并行或串行执行技能；达到上限时新请求返回 409。

## 环境要求

| 用途 | 要求 |
| --- | --- |
| 运行已构建项目 | Java 17 或以上、完整的 `lib/` 依赖目录、可写的调查输出目录 |
| 使用 `build.sh` 构建 | JDK 17 或以上，以及 Bash、标准命令行工具 |
| 完整智能体调查 | 服务进程可访问的 OpenAI Chat Completions 兼容模型接口，支持工具调用 |
| 运行 `test-progress.sh` | JDK 17 或以上、Node.js；Node.js 仅用于前端开发测试，部署运行不需要 |

推荐使用 JDK 17 构建和运行。项目不内置模型，也不要求启动 MySQL。所需 Java 依赖已放在 `lib/`，推荐构建方式不需要在线下载 Maven 依赖。

以下命令均在包含 `build.sh`、`run.sh`、`pom.xml` 的项目根目录执行。

## 快速开始

### 1. 检查 Java 环境并构建

```bash
java -version
javac -version
chmod +x build.sh run.sh
./build.sh
```

确认 `java` 和 `javac` 使用预期的 JDK。构建产物为：

```text
target/credit-analysis.jar
```

`build.sh` 使用 `javac --release 17`，在独立临时目录编译后替换 JAR，避免 IDE 自动编译覆盖正式构建结果。`pom.xml` 同样配置了 Java 17；若使用 Maven 离线构建，需事先准备好 Maven 本身及所需插件缓存。

### 2. 首次准备模型配置

已有 `.env` 时保留原配置。首次使用可复制示例：

```bash
if [ ! -f .env ]; then cp .env.example .env; fi
```

编辑 `.env`，填写内网接口的实际参数：

```dotenv
LLM_BASE_URL=http://model.internal:8000/v1
LLM_MODEL=your-model-name
LLM_API_KEY=replace-with-your-internal-api-key
LLM_STREAM=false
LLM_NATIVE_STEPS=false
```

| 参数 | 说明 |
| --- | --- |
| `LLM_BASE_URL` | 模型接口基础地址，通常填写到 `/v1`；程序请求 `/chat/completions`，也兼容配置完整的该端点地址 |
| `LLM_MODEL` | 内网接口支持的实际模型名称 |
| `LLM_API_KEY` | 内网接口密钥；完整调查模式要求此项非空 |
| `LLM_STREAM` | `true` 或 `false`，默认 `false` |
| `LLM_NATIVE_STEPS` | 步骤使用服务端原生结构化输出，默认 `false`。切换模式会使旧断点失效 |
| `LLM_MAX_CONCURRENCY` | 单次调查的模型并发槽位，默认 3 |
| `LLM_TIMEOUT_SECONDS` | 单次模型请求超时秒数，默认 1800 |
| `LLM_MAX_ATTEMPTS` | 模型请求最大尝试次数，默认 3 |
| `LLM_RETRY_INITIAL_BACKOFF_SECONDS` / `LLM_RETRY_MAX_BACKOFF_SECONDS` / `LLM_RETRY_BACKOFF_MULTIPLIER` | 重试退避初始值、上限与倍数，默认 2 秒 / 30 秒 / 2.0 |

接口必须支持 `tools/function calling`。关闭原生模式时使用 SDK 的 `generate_response` 工具机制。开启前请确认模型服务同时接受工具和严格 JSON Schema，并能处理可选字段及局部修正。阶段分析和纠错请求会发送 `response_format.type=json_schema` 和 `strict=true`。报告写作仍使用 Markdown。服务不兼容时将开关设回 `false` 后重启，不自动重复请求。步骤注册审计记录中的 `native_steps` 表明本次配置。

模型请求重试只针对 5xx（501、505 除外）、429、408、425、超时与连接异常，4xx 业务错误立即失败；尝试次数与退避由 `LLM_MAX_ATTEMPTS` 和 `LLM_RETRY_*` 控制。每次底层 HTTP 尝试写入 `runs/<调查ID>/diagnostics/<节点键>/http-attempts.jsonl`，包含请求序号、阶段、URL、状态码、开始/结束时间、耗时、字节数、错误类型及是否可重试；每次模型调用写入同目录 `model-calls.jsonl`，包含等待并发槽位的 `slot_wait_ms`、调用耗时、HTTP 请求次数、重试次数与 Token。`summary.json` 的 `model_usage`、`model_capacity` 汇总调用数、重试数、模型耗时与槽位等待占比 `slot_wait_ratio`，用于判断耗时来自排队、重试还是模型生成。

如需比较原生结构化输出与兼容模式，可在不启动网页的情况下用同一请求运行两次：

```bash
./run.sh --ab-native \
  --company-id DEMO001 \
  --company-name 示例制造股份有限公司 \
  --report-period 2025 \
  --scenario 贷前尽调 \
  --operator tester
```

结果分别输出 `native` 与 `baseline` 的耗时、步骤成功率、降级率、证据引用数、解析方式、模型调用次数与 Token，并给出 `summary.recommended`。

环境变量覆盖 `.env` 中的同名配置。密钥由服务端读取，不在网页填写。

### 3. 启动网页

```bash
./run.sh
```

打开 [本机工作台](http://127.0.0.1:8000/)。企业 ID、财报年度、调查场景和操作人必填。使用真实接口时还须提供企业名称。可另填用户材料和授信项目展示字段。

当前模拟财报覆盖 2022—2025 年。可用以下命令检查首页是否可访问，这项检查不会创建任务，也不会验证模型或业务网关。

```bash
curl -fsS -o /dev/null -w 'HTTP %{http_code}\n' http://127.0.0.1:8000/
```

自定义端口和输出目录：

```bash
./run.sh --port 8001 --runs-dir ./runs
```

指定其他配置文件：

```bash
ENV_FILE=/path/to/project.env ./run.sh
```

### 网页结果展示顺序

网页按“调查录入 → 流水线执行 → 红线复核 → 报告产出”分四个阶段展示。流水线成功后停留在执行页，点击“下一步：红线复核”查看 D1–D7，再点击“下一步：报告产出”查看报告；支持返回上一步。调查运行中也可随时点击顶部“报告产出”进入报告阶段，逐份查看已经完成的智能体报告，不必等全部九份报告产出。项目资料库入口位于阶段导航条中“报告产出”旁，不属于调查阶段，任何阶段或尚无任务时都可切入。

执行页左侧的智能体流水线根据后端返回的 `nodes[].upstream` 按依赖层级排列，同层保留配置顺序。当前首批依次为行业分析、风险逆向思维链、反欺诈多模态交叉验证、股权穿透及关联方分析、财务报表深度分析。尽调主引擎、关联交易和信贷风险提取在第二层，企业风险预警在第三层。执行中已启动的节点排在等待节点之前，选中的智能体和步骤详情保持不变。排序仅用于流水线展示，后端仍在各节点依赖满足时立即调度。

报告阶段以单行标签列出合并报告和各技能报告：已生成的报告可直接点开，未完成的技能显示“还未生成”，轮询会自动补齐新完成的报告。运行中只开放单技能报告 HTML 视图和原始 Markdown，合并报告、红线复核入口、PDF 下载和“打开合并报告”仍只在正式交付后开放。单技能 HTML 预览复用合并报告的技能面板：尽调主引擎仍显示当前在线编辑器三栏紧凑版式，其余技能按完整宽度展示，不再使用旧版窄栏目录模板。单技能报告在 agent 完成时立即写入 `runs/<调查ID>/reports/live/<key>.md`，后续统一归档仍使用原有正式路径；运行中状态快照通过新增的 `live_reports` 暴露这些报告地址，不改变 `reports` 的交付语义。

### 项目资料库（常驻入口，服务端持久化）

点击导航条“项目资料库”切到整页视图，点“返回工作台”回到原调查页面；数据从 `GET /api/library` 读取，保存在服务端的 `runs/library.json`，刷新、重启服务或更换设备仍可查看。资料库表格展示客户名称、产品、申请金额、期限、资金用途、最近入库、运行次数、报告份数、数据口径和状态，支持按客户名称搜索、按产品筛选。点击报告份数打开原调查的合并报告，点击客户名称回到对应调查工作台。同一客户同一产品再次产出报告时记入同一次项目的下一次运行；同一调查 ID 重复归档不会重复计入运行。

资料库只保存报告索引与跳转链接，报告正文仍在各自 `runs/<id>/` 目录，不复制文件。客户名称、报告期、场景和报告份数由服务端在任务成功时写入；申请金额、期限、资金用途、数据口径来自录入页“授信项目信息”，提交任务时经 `POST /api/library/fields` 按 jobId 登记到服务端，不参与调查分析。资料库是只读展示，不重跑调查、不修改报告或审计、不代表授信审批；服务端接口、报告产物和多任务访问边界保持不变。

调查进行中，中栏保持完整步骤视图。调查交付且已有合并报告和主引擎报告后，中栏上方展示主引擎速览（固定模拟示例，不读取实际调查数据，不写入正式报告），下方保留当前智能体的步骤和证据，可独立滚动。

工作台右栏顶部直接显示「十步工作流 · 门控」，底部审计日志可独立滚动。门控保留原有十项名称和顺序，调查期间统一显示「待汇总」。全部智能体完成后，只读取尽调主引擎的状态。门控 0、1–4、5、6、7、8–9 分别对应阶段 0–5，同一阶段覆盖的门控共用状态，进度按十项计数。阶段覆盖关系取自事件的 `covered_checks`，缺失时使用后端计划的 `phase_checks`。旧任务有独立步骤记录时优先显示原记录。

### D1–D7 红线复核

红线复核默认用七行紧凑总览展示全部状态和简要判断；点击每项“查看依据”展开完整判断、红线条件、核查依据和原文。右侧说明合并为默认折叠的说明栏。报告内的技能切换使用按文字宽度排列的普通标签按钮。

红线复核合并年度财务科目计算和智能体判断，不新增模型调用或业务节点。缺少必要证据、报告判断冲突或报告与计算矛盾时保留待核实。结果只供复核，不执行征信授权、人工审批或授信放行。

报告仍在原有九技能流程中生成；新增的是展示顺序，不会等点击下一步才重新调用模型写报告。红线展示数据保存为 `runs/<调查ID>/redline-review.json`，成功任务的状态 API 通过 `redline_review` 返回。

### 全局只读问答

工作台右下角的“全局问答”可在执行、红线复核和报告阶段使用。入口与窗口标题栏都支持拖动；也可聚焦后按 `Alt + 方向键` 移动，按 `Esc` 收起窗口。手机端会限制在屏幕范围内。

问答回复支持标题、加粗、列表、引用、代码和表格排版。原始 HTML 会转义，回答正文中的图片和外部链接仅显示文字；原文出处仍通过调查专属链接打开。

问答只读取当前调查目录中的已校验报告、已完成业务步骤摘要、D1–D7 展示结果及报告交付失败诊断。调查未完成时显示实际已生成的资料数量，并保留“模拟数据”“资料不足”“待核实”等限制。失败报告正文和模型原始回复不作为已交付报告使用。按当前问题优先检索相关片段，跨技能分配资料范围，上一轮问题只用于明确的追问。引用可展开并打开原文；未覆盖的问题明确说明依据不足。

完整调查模式使用同一套 `LLM_*` 配置，通过独立 AgentScope Agent 回答，只有结构化回答工具，不注册业务工具。模型使用本次检索资料的短编号引用，由服务端附上可核对的原文片段，兼容结构化结果和带明确来源编号的文本回复。若模型额外返回摘录，该摘录仍须与原文匹配。引用无效或模型不可用时，按当前问题直接分点展示相关风险、资料缺口或失败记录；没有对应资料则明确说明，不再仅展示通用提示和链接。

问答不重跑调查、不取新数据，不修改报告、步骤结果、红线文件或调查审计。对话保存在当前页面内存，切换调查会隔离对话，刷新页面后清空。未增加数据库或部署组件。

只读问答接口：

| 请求 | 用途 |
| --- | --- |
| `GET /api/jobs/{id}/qa/context` | 当前调查可解读资料数量与范围 |
| `POST /api/jobs/{id}/qa` | 提问，JSON 为 `{"question":"当前主要风险是什么？","history":[]}` |
| `GET /api/jobs/{id}/qa/sources/{source_id}` | 回答所引用的当前调查原文片段 |

`history` 可省略，最多6条 `user` / `assistant` 消息。问题最多2000字；回答返回 `answer`、安全渲染的 `answer_html`、`citations`、`answer_mode`、`notice` 和本次范围快照。接口沿用现有服务的调查访问边界，服务重启后可恢复本版本保存的任务展示记录，执行中断不会自动重跑。

### 报告页与 PDF 下载

报告产出阶段直接展示报告，不再显示顶部任务状态、企业概览和事件接收提示。返回红线复核、打开合并报告以及所有下载按钮位于报告预览下方。下载提供九份技能 PDF 和包含九个技能的合并 PDF，不再显示 Markdown 下载入口。

PDF 按需从已有报告导出，不调用模型，不改写原始报告、调查结果或审计文件。由 Java PDFBox 生成，支持中文嵌入字体、A4 分页、表格换行及跨页重复表头。PDF 的纸张排版与网页不同，报告正文、数值及口径说明沿用原文。Java 17 内网运行不需要 Python、Chrome 或系统字体安装。

| 接口 | 用途 |
| --- | --- |
| `GET /api/jobs/{id}/pdf/all` | 下载九技能合并 PDF |
| `GET /api/jobs/{id}/pdf/financial` | 下载财报 PDF |
| `GET /api/jobs/{id}/pdf/{技能key}` | 下载指定技能 PDF |

成功任务状态中的 `pdf_reports` 提供上述地址。尚未完成的任务返回409；并发导出繁忙时返回429。原有 `reports` 接口保留用于网页展示及兼容，报告内部仍以 Markdown 归档，不影响现有模型写作和交付校验流程。新增的 `GET /api/jobs/{id}/reports/{key}/view` 把已完成单技能报告渲染为内嵌 HTML，运行中的工作台报告标签通过它预览；合并 HTML 和 PDF 的门禁保持不变。

离线部署请保留 `lib/pdfbox-app-3.0.8.jar`。中文字体和 SIL OFL 许可证位于 `src/main/resources/fonts/`，已随构建打包进 JAR；字体及 Java 依赖均无需在内网临时下载。

## 信贷系统接入：传参后返回调查工作台

信贷系统后端调用风控引擎的 `POST /api/jobs`。引擎先保存任务记录，再交给后台执行，立即返回 `job_id` 和 `workbench_url`。信贷系统保存这两个值，客户经理直接打开工作台地址或在 iframe 中展示；页面从地址绑定的任务读取参数和进度，无需再次填写企业信息，关闭页面不会停止后台调查。

### 内网地址配置

保留现有 `LLM_*` 模型配置，在 `.env` 中增加：

```dotenv
SERVER_HOST=0.0.0.0
PUBLIC_BASE_URL=http://risk-engine.internal:8000

# 作业层：默认并发 2，且不超过 LLM_MAX_CONCURRENCY；单项调查默认 2 小时超时
JOB_CONCURRENCY=2
JOB_TIMEOUT_SECONDS=7200

# runs/ 保留最近 20 次或 30 天内任务，其余压缩到 runs/archive/
RUNS_RETENTION_COUNT=20
RUNS_RETENTION_DAYS=30
RUNS_ARCHIVE_DIR=archive
```

启动：

```bash
./run.sh --port 8000
# 也可使用 ./run.sh --host 0.0.0.0 --port 8000
```

`PUBLIC_BASE_URL` 必须是客户经理的浏览器实际可访问的服务根地址，不能填写 `0.0.0.0`。经反向代理访问时填写网关的外部根地址，例如 `https://risk.internal.example`，由网关将 `/`、`/workbench/`、`/api/` 和静态资源转发到本服务。当前使用独立服务根路径，不支持在该配置中填写 `/risk/` 等路径前缀。留空时按直连请求的 `Host` 返回 HTTP 地址，不自动信任转发头。

`JOB_CONCURRENCY` 控制同时排队/执行的调查数，默认 2，启动时会自动收敛到 `LLM_MAX_CONCURRENCY`；`JOB_TIMEOUT_SECONDS` 到点后中断工作流并标记失败、保留断点，可重新调查。`RUNS_RETENTION_COUNT` / `RUNS_RETENTION_DAYS` 任一命中即保留（次数或天数），其余 `runs/<id>/` 会压缩为 `runs/archive/<id>.zip` 并写入 `archive.json` 索引，避免约 3.3MB/次的产物无限堆积。

### 发起调查

```bash
curl -X POST 'http://risk-engine.internal:8000/api/jobs' \
  -H 'Content-Type: application/json' \
  -d '{
    "request_id": "LOAN-2026-0001-DD-01",
    "company_id": "DEMO001",
    "company_name": "示例制造股份有限公司",
    "report_period": "2025",
    "scenario": "贷前尽调",
    "operator": "customer-manager-001"
  }'
```

| 参数 | 说明 |
| --- | --- |
| `request_id` | 建议传入，信贷系统本次调查请求的唯一编号，1—128位字母、数字或 `_.:-`。可用 `Idempotency-Key` 请求头代替；两处同时传入时须一致 |
| `company_id` | 必填，企业 ID，沿用现有1—64位字母、数字、下划线或连字符规则 |
| `company_name` | 企业名称，真实数据模式必填，最多 200 字 |
| `report_period` | 必填，四位年度字符串，如 `"2025"` |
| `scenario` | 必填，调查场景，如 `"贷前尽调"` |
| `operator` | 必填，客户经理或发起人的标识 |
| `mode` | 可省略，仅支持 `agentscope`。其他值返回 HTTP 400 |
| `user_materials` | 可选，已有材料的纯文本，沿用现有格式；整个请求体上限为 16 KiB，中文按 UTF-8 字节计入 |
| `interface_params` | 可选，扁平的接口参数对象，见[完整请求示例](config/investigation-request.example.json) |

新任务返回 **HTTP 202**，示例：

```json
{
  "id": "0123456789abcdef0123456789abcdef",
  "job_id": "0123456789abcdef0123456789abcdef",
  "request_id": "LOAN-2026-0001-DD-01",
  "status": "queued",
  "reused": false,
  "workbench_url": "http://risk-engine.internal:8000/workbench/0123456789abcdef0123456789abcdef",
  "status_url": "http://risk-engine.internal:8000/api/jobs/0123456789abcdef0123456789abcdef",
  "events_url": "http://risk-engine.internal:8000/api/jobs/0123456789abcdef0123456789abcdef/events"
}
```

`status` 是返回时的实际状态，后台已启动时可能为 `running`。旧字段 `id` 保留，与 `job_id` 相同。`Location` 响应头指向 `status_url`。返回工作台地址不表示报告已完成。

### 展示与后续查询

- 信贷系统打开 `workbench_url`，或作为 iframe 的 `src`；专属页直接进入该项调查，不显示参数录入表单或“新建调查”按钮。
- 每个地址固定对应一个 `job_id`，不会被浏览器缓存中的另一项调查覆盖。地址不存在时显示错误，不自动切换到其他企业。
- 页面沿用 SSE 和轮询展示真实执行过程，结束后仍按“流水线 → 红线复核 → 报告”点击下一步展示，并可使用只读全局问答。
- 信贷系统后端可通过 `GET status_url` 查询进度。各状态对应的可用产物见[任务状态与续跑](#任务状态与续跑)。
- 相同 `request_id`、相同参数重复提交返回 **HTTP 200**、`reused: true` 和原任务地址，不重复执行。参数改变返回 **409**。需要重新调查时使用新的 `request_id`，不要重复使用旧请求编号。
- 并发上限由 `JOB_CONCURRENCY` 控制（默认 2，且不超过 `LLM_MAX_CONCURRENCY`）；达到上限时新请求返回 **409**，不会创建一个未执行的新任务，由信贷系统稍后重试。
- `request_id` 不是企业 ID。同一家企业不同年度、不同场景或重新调查，应使用不同请求编号。

信贷系统从后端发起 HTTP 请求，不需要为这条调用配置浏览器 CORS。iframe 展示与统一身份认证、访问权限按实际内网网关方案接入；本次没有新增 SSO 协议或回调通知，信贷系统可使用状态查询接口。

### 任务状态与续跑

查询和控制任务前可先读取状态快照中的 `can_cancel`、`can_resume` 和各节点的 `restart_steps`。

| 方法与路径 | 用途 |
| --- | --- |
| `GET /api/jobs/{job_id}` | 读取任务快照、节点、事件数和当前可用的报告地址 |
| `GET /api/jobs/{job_id}/events?history=1` | 读取历史事件 |
| `GET /api/jobs/{job_id}/events?after=0` | 订阅 SSE，重连时将 0 替换为上次收到的事件序号 |
| `GET /api/jobs/{job_id}/audit` | 获取调查审计记录 |
| `POST /api/jobs/{job_id}/cancel` | 发送 JSON 对象 `{}` 请求取消，返回 202 后继续查询原任务 |
| `POST /api/jobs/{job_id}/resume` | 发送 JSON 对象新建续跑任务，返回 202 和新任务地址 |

| `status` | 如何处理 |
| --- | --- |
| `queued`、`running` | 继续监听进度。已完成的单项报告可从 `live_reports` 预览 |
| `succeeded` | 读取 `reports`、`pdf_reports` 和 `redline_review`。部分技能可能受限，仍需核对报告提示 |
| `partial` | 仅部分分支完成。通过 `drafts` 查看复核稿，无正式合并报告 |
| `failed`、`cancelled` | 查看 `error` 和审计事件。任务超时按 `failed` 处理 |
| `limited` | 兼容历史受限交付，保留报告和红线复核入口 |

**交付成功不代表所有证据齐全。** 全部节点交付时，即使有受限稿，新任务仍返回 `succeeded`。服务端 `runs/<job_id>/summary.json` 中的 `limited_agents` 和 `requires_manual_review` 标明受限情况。不要只凭任务状态判断授信风险。

只有已结束的 `agentscope` 任务可以续跑，且数据模式须与原任务一致。

**已交付调查的“重新调查”只运行所选智能体。** 例如发送 `{"agent":"related_party"}`，系统读取原股权与财务节点的交接结果供关联交易分析使用，其余八个节点均不取数、不调用模型。原调查保留，新任务的 `single_agent` 标明重跑节点。工作台默认选中它，其他节点统一显示“已沿用”。合并报告与红线复核基于新旧报告重新汇总，下游企业风险预警仍是原稿，需更新时请在新任务中单独重跑该节点。缺少必要报告时拒绝启动，不自动切换到全流程。

**整条工作流续跑**可传 `{}` 自动复用有效断点。未完成交付的任务通过“新建续跑任务”恢复，选择节点表示强制重算它，其他节点仍需检查断点。仅按需取数节点支持指定起始步骤，例如从尽调主引擎的“阶段1：主体、治理与集团关系”开始（该阶段保留原检查编号 4）：

```bash
JOB_ID='替换为原任务的 job_id'
curl -sS -X POST "http://127.0.0.1:8000/api/jobs/$JOB_ID/resume" \
  -H 'Content-Type: application/json' \
  -d '{"agent":"due_diligence","step":"skill_step:4"}'
```

整条工作流续跑保留原任务并生成新 ID。系统重新核对数据来源、配置、上游报告与断点内容，校验不一致时重新分析。复用断点仍可能发起业务查询。详见[调查断点与重试](docs/调查断点与重试.md)。

### 地址与服务重启

HTTP 任务的 `runs/<job_id>/job.json` 保存请求参数、请求编号、状态和产物索引。保留同一输出目录后，服务重启可恢复已保存任务的查询、报告访问和请求去重。没有 `job.json` 的目录不会自动导入。重启前未完成的任务标记为失败，需主动续跑或使用新的 `request_id` 重新提交。

`runs/` 中可能包含企业材料、接口数据、模型输出及审计记录。请限制目录和工作台的访问权限，分享诊断文件前先脱敏。

## 命令行运行

### 使用内网模型执行完整调查

配置好 `.env` 后：

```bash
./run.sh --cli \
  --company-id DEMO001 \
  --company-name 示例制造股份有限公司 \
  --report-period 2025 \
  --scenario 贷前尽调 \
  --operator tester \
  --user-materials '本次需要重点关注的企业背景、材料摘要或风险事项'
```

CLI 仅支持 `agentscope`，无需传入 `--mode`。可用 `--runs-dir` 指定输出目录；默认 `runs/` 相对于启动进程的当前工作目录。

## 调查执行流程

[JobService](src/main/java/com/credit/job/JobService.java) 管理任务并发、超时和生命周期。[Analysis](src/main/java/com/credit/pipeline/Analysis.java) 为同一调查创建共享数据提供器，调用 [AgentTeamPipeline](src/main/java/com/credit/pipeline/AgentTeamPipeline.java) 并汇总报告。AgentScope Java 2.0.4 的 `LocalTeamClient` 使用内存任务板，Java 线程池调度已满足依赖的节点，`ReActAgent` 执行模型调用。下游从任务板读取直接上游的结构化结果。

```mermaid
flowchart LR
    A[行业分析] --> D[尽调主引擎]
    E[股权穿透] --> D
    F[财务报表分析] --> D
    E --> G[关联交易排查]
    D --> I[企业风险预警]
    F --> G --> I
    F --> H[风险结构化提取] --> I
    B[风险逆向思维链] --> I
    C[反欺诈交叉验证] --> I
```

节点及依赖来自 [workflow.json](config/workflow.json)。[Skills.checklist](src/main/java/com/credit/agent/Skills.java) 从各技能的 `SKILL.md` 解析形如 `### 步骤1：标题` 或 `### 阶段1：标题` 的三级标题。未配置阶段的节点按文档顺序执行，步骤 ID 为 `skill_step:1` 等。修改标题格式或编号时需同步检查步骤解析和断点。

### 统一取数和交付校验

两种模式读取同一份 [接口配置](config/data-provider.internal.json)。`allowed_tools` 控制授权，`required_tools` 控制分析开始前的必查项。旧版仅模拟环境全量预取的开关已移除，外部配置也应移除该开关并同步主引擎和行业节点。两种模式共用阶段、科目计算、证据检查、报告规则与红线库。模拟响应只用于演示，不是对同名企业的实际核验。

真实接入前须完成七个接口的请求契约、响应映射、金额倍率与币种、网关地址及鉴权确认。仓库样例的七个 `contract_confirmed` 当前均为 `false`，直接切到真实模式会被拒绝。确认后用 `DATA_PROVIDER_CONFIG` 指向已完成接入的配置，切换 `DATA_PROVIDER_MODE=mock` 或 `real` 并重启。模拟读取本地响应，真实请求走 HTTP，禁止失败后回退到模拟。来源标识和免责声明按实际数据生成。

- 行业分析读取工商行业与登记范围，企业名称不能替代行业或实际主营证据。股权图谱权重不能直接作为持股和表决权比例。缺失材料不能单独支持高风险评级。
- 业务阶段只返回标题或占位词时进入修正，仍失败则隔离该判断。对常见显式金额按年度、元、万元、亿元检查。主引擎遇到本期自由现金流草算时用已取得科目重算，财务报告中的已知文字算式在本地转换。无法安全转换的内容继续走交付校验。
- 主引擎在交付前合并规则计算与证据判断。报告摘要、七项明细与复核页使用同一份结果。单独重跑财务时不重新调用主引擎，只刷新新版任务副本的红线区。历史任务原件不改写。

### 报告执行方式

[workflow.json](config/workflow.json) 的 strategy.analysis_mode 支持两种方式。

- direct_report 用于除尽调主引擎外的八个智能体。Java 执行授权取数及阶段 0 资料确认。模型读取 Skill、模板、已取得的业务资料及上游分析，直接完成分析和 Markdown 撰写。首稿通过时每个直接成文节点只调用一次模型。没有中间模型步骤 JSON。
- phased_report 为默认值。尽调主引擎继续执行六个业务阶段，最后独立成文。将普通智能体的 analysis_mode 改回 phased_report 并重启即可对照。执行策略变化会使旧断点失效。

风险提取直接查询工商资料。财务节点通过交接文件提供已核验的部分年度科目及现金流核算结果，Java 按现有规则计算适用风险条件并核对报告中的已支持金额及指标。上游财务结论与本地查询分别列示。旧交接缺少对应字段时不能补造金额。股权穿透使用工商及图谱，图谱权重不能认定为持股比例。

八个直接成文节点不按缺口数量或比例拦截。仍检查正文、身份、来源、指标、红线和模板规则。可定位的来源、指标、红线冲突和模板缺章优先只修订一节，Java 合并后重新校验全文。模型改写为完整报告时按全文草稿采用，不再因“必须只返回一节”被丢弃；仅返回标题、目录或空稿仍被拒绝。无法定位的问题触发全文修订，无法安全交付时先隔离冲突内容。diagnostics 保留原始响应、合并后的规范稿及校验结果。通过校验的正常报告按二级章节生成 report_section 引用，供下游按章节追溯。

校验陷入停滞或恢复稿不可用时，优先从历次稿件中选择错误最少、章节最全的一版交付全文，并把未解决项汇总为文末“调查限制及待核实事项”，不再退化成只列步骤摘要的受限稿。只有完全没有可用正文时才走受限稿。日志保留降级原因，已交付正文不删除。

### 正文整理与风险交接

程序将已识别的财务字段代码替换为科目名称，整理常见的会计等式与证据编号。原始响应仍存于 diagnostics。修订可定位的章节时记录 repair_N.json，按原位置替换或按模板补入缺少的章节，再做全文校验。无法定位时仍可能请求全文修订。

财报的纯排版偏差由 Java 在归一化阶段兜底，避免模型为格式反复修订：模板外的三级标题降级为加粗段落并保留全部正文；1.3 收敛为四条简述且不超过 220 字；指标别名（如“净利率（归母）”）归一到模板口径；现金流组合表补全“典型解读”行；模板未设表格的章节里的表格转成列表保留内容；科目代码、英文执行状态和残留等号/除号/乘号改为业务表述；文末缺失的分析人、复核人和报告日期自动补齐。数据来源与免责声明由系统追加，校验时两侧同步剔除，不把系统章节算作模型违规。兜底只改排版与字段，不改动分析结论或数值。回归用例见 [ReportFormatFallbackTest](src/test/java/com/credit/agent/ReportFormatFallbackTest.java)。

正式交付的直接成文报告按章节交接。Java 从二至四级风险标题整理“已识别风险”“潜在风险”“资料缺口”，并兼容“风险点R1”等历史标题。risk_items 保存事项、分类、依据摘录和所属章节，下游通过 ref 对应上游章节。分类依据模型标注和文本规则，仅作调查线索，不能代替红线判定。未按约定标注的叙述或表格不会自动提取为风险。受限稿不提取新风险事项。

### 九个智能体的业务阶段

[analysis-phases.json](config/rules/analysis-phases.json) 配置每个阶段的目标、检查项和对应章节。直接成文节点仅运行 Java 资料确认，后续分析要求随 Skill 进入写作请求。只有分阶段节点逐阶段生成分析结果。

| 节点 | 业务阶段 | 常规模型调用数，含一次成文 |
| --- | --- | --- |
| 股权穿透 | 资料确认后直接分析成文 | 1 |
| 财务分析 | 盈利与资产负债、现金流与偿债风险 | 1 |
| 尽调主引擎 | 主体治理与集团关系、行业、经营真实性、财务、资信与授信建议 | 6 |
| 行业分析 | 定位与竞争、产业链与授信风险 | 1 |
| 风险逆向 | 信号与假设、反证与判断 | 1 |
| 反欺诈 | 材料一致性、交叉验证 | 1 |
| 关联交易 | 关联关系、交易与占用 | 1 |
| 风险提取 | 资料确认后直接分析成文 | 1 |
| 企业预警 | 多源事件、分级与趋势 | 1 |

合计 5 次阶段分析、9 次报告成文，共 14 次模型调用。以上是无补查、修正、重试时的计划调用数。每个阶段以 `checks` 首项作为审计与续跑 ID，`covered_checks` 保留原检查清单。配置加载时检查遗漏、重复及核心检查归属。阶段使用成员的资料范围并集。阶段配置变化会使旧断点失效。历史报告保持原样。

- 股权报告区分登记股东、图谱权重、直接持股和交易线索。已知关系可独立分析，缺少一致行动安排或表决权证据时保留控制认定边界。
- 财务分析复用 Java 指标引擎，预填最近最多三个年度的可计算表格项。Java 另算资产负债及利润勾稽差额、自由现金流和扣除资本开支及本息后的余额。缺少必要科目时不补零。模型负责解释变化、矛盾和风险。
- 主引擎按[正式模板](skills/credit-due-diligence/assets/due-diligence-report-template.md)分配一至八章，写作时综合核心结论。有证据时检查章节及正文是否缺失，附加的证据表不能代替正文。证据真实性、金额、身份、来源与红线校验继续执行。

**新调查对比建议**。使用 `DATA_PROVIDER_MODE=mock`、年度 `2025` 和同一调查场景。两种模式均按同一份 `required_tools` 执行，行业分析预取工商和财报，主引擎预取全部七项。共享样例会影响读取相同接口的其他节点。

1. 登记控股股东为模拟股东甲有限公司，图谱权重为 0.6。报告应说明对外投资方向，不能由权重直接认定持股 60%。
2. 2025 年收入增长约 4.17%，应收账款增长约 19.79%，存货增长约 12.85%。经营净现金流 1,425.6 万元，扣除资本开支 800 万元后，相对 1,000 万元本息有 374.4 万元缺口。
3. 近 12 个月第一大客户销售占比 38%，含税开票 1 亿元，账户流入 1.03 亿元。主引擎应解释两种口径的差异及回款压力。未提供的合同、征信或逐笔流水仍应明确列为核查限制。

本次也调整了模拟应收账款、存货及工商图谱等字段。与旧任务对比时请分开看数据变动和分析质量。耗时、请求次数及修正情况可查 `diagnostics/<节点键>/model-calls.jsonl` 和 `attempt_*.validation.json`。

### 九技能依赖与业务步骤

| 节点 | 技能 | 必需直接上游 | 步骤数 |
| --- | --- | --- | --- |
| `industry` | 行业分析 | 无 | 1 |
| `risk_evidence` | 风险逆向思维链 | 无 | 1 |
| `verification` | 反欺诈多模态交叉验证 | 无 | 1 |
| `due_diligence` | 尽调主引擎 | 行业分析、股权穿透、财务分析 | 6 |
| `equity` | 股权穿透及关联方分析 | 无 | 1 |
| `financial` | 财务报表深度分析 | 无 | 1 |
| `related_party` | 关联交易识别与风险排查 | 股权穿透、财务分析 | 1 |
| `risk_extraction` | 信贷风险结构化提取 | 财务报表深度分析 | 1 |
| `enterprise_warning` | 企业风险预警分析 | 关联交易、风险提取、交叉验证、风险逆向、尽调主引擎 | 1 |

行业、风险逆向、反欺诈、股权、财务五个节点可同时调度。单次调查的模型并发仍由 `LLM_MAX_CONCURRENCY` 控制，默认 3。每个节点只等待自己的直接上游。

### 智能体执行策略和报告校验

[工作流](config/workflow.json) 每个节点通过 `execution` 选择按需或预加载取数，`strategy.profile` 选择已注册的执行实现，`validation` 按顺序引用校验组。预加载使用 `financial` 或 `related`，按需使用 `standard` 或 `warning`。策略控制取数参数、报告提示、模板、正文规范化和校验。新增专用计算或全新模板处理算法仍需注册 Java 实现。全流程指定一个 `risk_review` 报告来源，当前为尽调主引擎。

```json
{
  "execution": "on_demand",
  "strategy": {
    "profile": "standard",
    "validation": ["base", "standard", "check_due_diligence"],
    "risk_review": true
  }
}
```

[报告校验规则](config/rules/report-validation.json) 中每条规则以组名和 `id` 唯一标识。可用 `values` 声明检查项，或用 `spec` 引用 [原有指标清单](src/main/resources/validator-specs.json) 中该节点的字段。支持 `any`、`all`、`prefix`、`min_count`、`regex`、`forbidden_regex`、`forbidden`、`markdown_fields`，以及展示规范和财报表格结构专用检查。可用 `when` 限制正文包含指定内容时才适用，`mock_only` 仅用于模拟接口。

`severity` 取 `info / warning / error / block`，用于诊断分级。在线交付由 `action` 单独控制。

| action | 行为 |
|---|---|
| record | 写入诊断，不发起修正 |
| review | 标记受限交付，须人工复核 |
| revise | 只将该类问题反馈给模型，沿用停滞保护 |
| block | 阻止该报告交付，不发起修正 |

每次校验的 `*.validation.json` 中，`findings` 记录全部规则命中，`errors` 仅列模型修正项。原命令行文本校验使用同一引擎的 `check_*` 组，按等级判定通过与否。此类规则在线默认只记录，避免旧章节或指标约定触发额外模型调用。结构化接口数据校验仍使用独立的数据契约。`base.analysis` 属于 `revise`，用于修正“已有资料未得到充分分析”等有效内容完整性问题，连续命中后停止无效修订并尝试受限稿恢复。

### 风险规则库

[风险库](config/rules/risk-library.json) 管理规则编号、等级、条件、依据、计算方法和证据步骤。规则注入调查步骤和主引擎报告提示，复核阶段读取本次已有数据。

- `semantic` 要求主引擎报告中有明确的编号、判断、具体依据，并且 `evidence_steps` 指定的步骤均完成、有证据引用且未标记资料缺口。证据引用表明步骤取得了材料，不能替代人工核对材料内容。
- `negative_and_rising` 按 `years` 取截至调查年度的连续年报。D3 要求每年经营现金流为负，且有息负债合计逐年严格增加。缺少科目、数据冲突、报表范围或币种不一致均留待核实。
- `ratio_and_semantic` 先核对比例和借款余额。D6 的货币资金须严格超过负债的 20%，且短期借款大于零，之后再由有依据的报告判断借款是否大额。不能仅凭比例认定触发。

每条结果保留 `status`、`method`、`severity`、`semantic_status`、`calculation_status`、`evidence`、`missing_evidence` 和 `reason`。单项重跑复用原财务交接中的 `risk_snapshot`。旧调查缺少快照或规则哈希变化时，相关计算项保持待核实。已保存的历史复核文件不自动改写。

修改配置后运行 `bash test-progress.sh` 验证，`bash build.sh` 打包并重启服务。工作流、报告校验规则及风险库纳入断点指纹。启动时检查策略、校验组、规则方法、财务科目及证据步骤引用。

### 独立会话和业务阶段

每次分析请求创建独立 AgentScope 会话，包括预加载的财务和关联交易节点。显式传入当前步骤所需的工具结果、近期步骤摘要和上游结果。预加载工具在节点开始时统一准备，不因新会话重复预加载。

[skill-context.json](src/main/resources/skill-context.json) 按原检查项选择字段、工具和参考资料。旧的 step_groups 合并请求已移除，非空旧配置会提示迁移。八个直接成文节点由 Java 确认资料，保留证据、审计事件和续跑断点，跳过中间步骤模型会话。主引擎仍按 analysis-phases.json 执行阶段分析。每阶段参考文件共享 12000 字符预算，按文件均分并保留完整行。证据原文和审计记录独立保留。上游交接使用短编号，写作与分析均省去重复的上游事实数组和风险快照。

`deterministic_steps` 列出无需调用模型、由 Java 直接产出结论的首步（行业、反欺诈、尽调、股权、财务、风险提取的步骤 0），输出 `parse_method=java_deterministic`、`summary_origin=java_rule`，仍执行原有步骤校验。必需数据源已实际尝试且全部失败、没有可用数据、上游结果或用户材料时，后续步骤不再调用模型，直接产出 `system_limited` 结果。

14 个准备或分析阶段各自保留状态、证据、诊断与审计。工作台默认折叠阶段证据。Java 将已完成、有证据的阶段风险线索去重后写入 risk_items，保留阶段、引用和缺口。下游按 ref 回查上游阶段，线索仍须复核。无有效线索时返回空数组，不能据此排除风险。

### 成文与修订

[report-quality.json](config/rules/report-quality.json) 对分阶段节点设置缺口起算次数 min_gaps 和每条分析允许的缺口数 gaps_per_observation。有依据时，缺口达到起算值且超过允许比例才因比例触发修订。三处以上缺口且无有效分析、全篇待核实、来源冲突、财务矛盾仍独立检查。财务表格按明确年度和已识别指标回填空缺，已有数字继续接受校验。

修订要求保留完整正文。仅返回标题时保留上一稿，诊断目录保存原稿、规范稿与校验结果。局部冲突可隔离，分析不足时尝试附加已核验的阶段依据。恢复稿须重新通过交付检查。无法安全保留时按错误数少、章节多的顺序选择最优稿交付，并把未解决项写为文末待核实事项；无可用正文才生成受限稿。历次稿件择优逻辑见 [TextDrafts](src/main/java/com/credit/agent/TextDrafts.java) 与 [ReportDraftRecoveryTest](src/test/java/com/credit/agent/ReportDraftRecoveryTest.java)。历史任务不回写。

### 按步骤选择参考资料和工具结果

9 个智能体的 70 个步骤都在 [skill-context.json](src/main/resources/skill-context.json) 中按 Skill 名和步骤标题配置。调整前先核对 [配置结构](config/schemas/skill-context.schema.json)。授权范围仍由 `data-provider.internal.json` 决定。

| 配置 | 含义 |
|---|---|
| `references` | 本步使用的参考文件。可用 `industry-analysis-guide.md#二` 选择以“## 二、”开头的章节。空数组表示无需附加资料，未配置时沿用非模板、非示例的参考文件。风险库和通用校验规则独立保留。 |
| `tools` | 优先放入当前提示的工具结果，按配置顺序分配预算。只读取已授权、已取得的快照，未配置时使用已有结果。按需节点也保留不超过 1000 字符的小型补充结果。 |
| `field_groups` | 顶层定义工具及字段代码，步骤通过组名引用。按需工具只展示选中的字段及对应说明、异常状态和证据编号，仍能按代码补查。未列入当前视图的字段不代表接口缺失。 |
| `codes`、`years`、`detail` | 控制按需财报的科目、年度数量和明细范围。 |
| `budget_chars` | 限制本步工具结果序列化后的字符数，包括证据编号。超限时从低优先级开始以提示替换整项明细，并撤销被省略的证据编号。 |

业务阶段取各成员参考资料、工具和字段的并集，同一来源有成员需要全部字段时保留完整范围。单步修正恢复该步配置。用户材料、上游交接和最终报告取数范围不随步骤裁剪。汇总多个工具结果时，各工具的原始快照保持独立。

财务和关联交易仍按授权清单完成前置准备。[ModelContext](src/main/java/com/credit/agent/ModelContext.java) 为财报同列数据使用列名和行数组，保留原始金额、零值、空值及来源。每个分析会话只注册尚未完整展示的专用工具，预算裁剪后仍可补查。重新读取财报明细不会清空已计算指标。按需智能体保留原有补查权限。运行 `bash test-progress.sh` 可验证配置、阶段资料选择、字段隔离、证据及 SDK 实际注册的工具。

### 证据编号与结构化交接

证据索引按调查和智能体隔离。每次请求只登记实际展示的证据，另保留本智能体前序已校验步骤实际引用的编号。再次使用时核对工具授权和取数快照（忽略查询轨迹），记录 `historical_evidence_reused`，仍执行原有金额、字段和事实检查。被裁剪且从未核验的编号、被拒绝的回答、跳过或系统降级步骤均不能新增历史证据。断点恢复先核对数据，再按已恢复步骤的编号和路径重建索引，短编号映射随断点保存，恢复后 `E001` 仍指向原字段，新编号从现有最大编号继续递增，不复用旧编号。

Java 为当前请求实际展示的字段和可用年度科目分配 `evidence_ids`。模型看到节点内的短编号，如 `E001`，审计、已核验历史和断点继续保存原始长编号。短编号只在当前调查的该节点内有效，不能跨调查或跨智能体复制。原生模式下，没有可补查工具且已有证据时，阶段分析和纠错的 Schema 将本次允许的编号列为枚举。仍可调用工具时，Java 随实际返回扩充证据清单，收到回答后校验，避免提前冻结编号。兼容模式由 Java 校验编号。模型通过 `evidence_refs` 引用编号，程序还原字段路径及标量值或年度金额，继续执行事实校验。空值、缺失、冲突科目不作为有效证据，真实零值保留。集合只作为整体来源。风险线索可通过 `risk_signals` 返回，需结合该步证据复核。

节点完成后将已校验的步骤结果、事实、风险线索、来源缺口、受限标记和报告摘要哈希写入 `handoffs/<节点>.json`。写作报告保留为 Markdown。单项重跑沿用原调查的交接文件，只有缺少交接文件的历史任务才回退到带标记的原报告。

### 按 Skill 步骤调用数据工具

源码注册位置、调用链及专用技能差异见 [工具注册与调用流程](docs/工具注册与调用流程.md)。

整组取数由 `DataProvider.load` 校验节点已启用，再把节点键直接传给 `BusinessDataClient.fetch`，按 `providers.<key>.calls` 加载接口组。无需在 Java 中为每个智能体维护同名分支。任务内按节点、请求上下文和接口参数缓存快照，调用者每次取得独立副本。按需工具首次取数走 `loadTool`，同节点后续查询从已取得的完整快照筛选。

七个通用技能（行业、风险逆向、交叉验证、尽调主引擎、股权穿透、风险提取、企业风险预警）使用按需工具，不再在启动时执行 `query_skill_data`。程序先执行 required_tools。直接成文节点只使用已准备的结果，主引擎可在分析阶段按 allowed_tools 补查。没有合适来源时返回资料不足或未执行，可选工具无需全部调用。最终报告撰写阶段不再追加查询。

| 工具 | 实际数据接口 |
| --- | --- |
| `query_business_info` | 元素工商 |
| `query_equity_graph` | 元素图谱 |
| `query_financial_data` | 财报信息 |
| `query_invoice_data` | 发票原始数据 |
| `query_fund_flow` | 人行资金流汇总指标，不含逐笔流水 |
| `query_internal_related_flags` | 行内关联名单命中标志，不含名单明细 |
| `query_litigation` | 法海涉诉 |

九个智能体的工具清单统一在 [data-provider.internal.json](config/data-provider.internal.json) 的 `providers.<key>.allowed_tools` 维护。工作台进度、工具注册、执行和准备完成检查均读取数据提供方的清单。

| 工作流 execution | allowed_tools | required_tools |
|---|---|---|
| on_demand | 模型在调查步骤内可用的工具，显式空数组表示不授权单工具查询 | 可选的必调子集，首步前由程序尝试 |
| prefetch | 按数组顺序预执行的全部工具，不能为空 | 不配置，清单内工具全部要求准备成功 |

顶层 `tools` 管理按需接口工具的说明及接口绑定。`providers.<key>.calls` 定义接口组和返回字段映射，`endpoints` 定义请求、响应和模拟数据契约。预加载先取得整组材料，专用工具在本地读取或计算。调整预加载清单不会改变 `calls` 的接口授权。

**旧配置迁移**　使用 `DATA_PROVIDER_CONFIG` 时，需将财务和关联交易节点原有的 `tools` 数组分别移到外部配置的 `providers.financial.allowed_tools` 和 `providers.related_party.allowed_tools`，顺序参照仓库默认配置。自定义工作流需删除节点级 `tools`。取数方式只需在工作流声明。旧数据配置保留同名 `execution` 时须与工作流一致。修改后重新打包并重启服务。

主引擎在分析前依次尝试工商、图谱、行内关联、发票、资金流、财报和涉诉查询，单项失败保留缺口。没有行业外部接口时不补造行业数据库查询。

同一次调查共享按接口和实际请求参数缓存的响应。`request_from_endpoint` 依赖在按需查询时补齐；信贷显式提供对应参数时不为该参数追加前置查询。审计工具事件归属实际 Skill 步骤，`query_trace` 标明本次及前置接口是查询（`interface`）还是缓存复用（`cache`）。

财务分析与关联交易两个专用技能继续使用原工具与前置准备流程。调查入口不再统一预查财报。Mock 与 real 的在线模式共用按需执行逻辑，异常处理见下文。

### 按需工具参数、复用与审计

以上七类工具共用 [QueryArguments](src/main/java/com/credit/agent/QueryArguments.java) 的参数声明与校验。每次查询先检查当前智能体的工具权限及执行阶段，再校验参数。财务分析和关联交易的预加载流程保持原有规则。

- 默认查询传 `{}`。指定字段用 `field_codes` 字符串数组，每次最多 30 项，先检查数量再去重。代码限 1 至 64 位英文字母、数字、下划线、点、括号和连字符。代码合法但未返回的字段保留缺失状态。
- 财报查询示例为 `{"report_period":"2025","field_codes":["SY02","SY07"]}`。年度不能晚于调查年度，查询全部年度时省略年度参数，展开全部明细用 `{"detail":true}`。不接受年度范围、跨年路径冲突、无明确年度的混合路径或字符串形式的布尔值。
- 程序可处理首尾空白、整数年度、`2025年度`、同年度证据引用（如 `2025/SY02`）和唯一匹配的中文字段名。财报使用科目目录，其他工具只查绑定接口的 `field_descriptions`。名称有歧义时要求传代码，不按近似名称猜测。
- 模型优先使用当前步骤 `queried_data` 中可见的结果，合并同工具、同年度的字段请求。补查明细时复用本节点完整快照，保留原始来源和首次取数轨迹。失败请求不会写入成功缓存。模型仍可按需发起补查。
- 审计文件 `runs/<job_id>/audit.jsonl` 的工具事件记录 `normalized_fields` 和成功查询的 `cache_hit`。失败时查看 `failure_category`。参数被拦截时，`invalid_parameter` 仅记录参数位置、类型或长度，`errors` 提供纠正提示，不写入错误参数原值。模型收到提示后可修正或直接使用已有证据。

| failure_category | 含义 |
|---|---|
| `parameter_validation` | 参数未通过本地校验，未请求接口，页面单独累计拦截次数 |
| `interface` | 接口请求、网关状态或响应契约异常 |
| `processing` | 本地数据处理、映射或执行异常 |
| `business_status` | 工具返回失败状态 |
| `cancelled` | 执行已取消 |

AgentScope 先检查工具参数结构。SDK 提前拒绝的类型错误、额外参数或超长数组可能不会进入 Java 工具审计。进入 Java 的调用逐次记录，工作台步骤卡按工具汇总。后续查询成功并不保证使用了与上次相同的筛选条件。历史记录不回填新的分类。运行 `bash test-progress.sh` 可验证参数处理、数据复用、SDK 纠错和页面计数。

### 步骤结果与报告交付

1. **准备数据**。按需节点先尝试必要工具，普通查询失败写入 `required_tool_failures`，供模型说明缺口。企业身份不匹配或任务取消会中断执行。预加载节点要求前置取数成功。
2. **逐步分析**。[SkillExecution](src/main/java/com/credit/agent/SkillExecution.java) 接收 `completed`、`insufficient_data`、`not_applicable`、`not_executed` 四类状态。成功证据放入 `evidence_refs`，缺失来源放入 `missing_sources`，明确未取得的引用可移入 `unavailable_refs`。步骤校验未通过时最多修正一次，仍无可靠结果时可排除该步结论并标记 `system_limited`。全部步骤均被系统降级时，该节点停止交付。
3. **独立撰写**。[Agents](src/main/java/com/credit/agent/Agents.java) 将模板、用户材料、直接上游结构化结果和分析快照交给独立写作会话。每次修订新建会话，仅附上一稿及校验问题。默认最多修订 3 次，重复稿件与错误触发停滞检测。修订停滞或符合降级条件的写作超时可产生受限稿。
4. **交接与汇总**。节点完成时即时保存单项报告，受限稿也可交给下游。九个节点分别完成交付校验后，程序归档 Markdown、合并 HTML 并生成红线复核和摘要。合并过程不额外调用综合分析模型。

### 步骤分级与交付状态

[workflow.json](config/workflow.json) 的每个节点用 `core_steps` 声明核心步骤，例如 `["skill_step:1","skill_step:2"]`。新节点未配置时按全部核心处理。配置检查拒绝空清单、重复编号及 Skill 中不存在的步骤。下面列出当前配置，编号对应各自的 SKILL.md。

| 智能体 | 核心步骤 | 判定依据 |
|---|---|---|
| 行业分析 | 0、2、6、7、8 | 输入、行业画像、景气与红线 |
| 风险逆向思维链 | 1、5、6 | 风险信号、敏感性测算与综合判断 |
| 反欺诈交叉验证 | 0、3、4、5 | 输入、检测点、证据交叉核实和聚合 |
| 尽调主引擎 | 0、2、4、6、7、8、9 | 主体、关联、经营、财务、资信与授信结论 |
| 股权穿透 | 0、2、4、5、8 | 主体、股权、实控人、关联方及红线 |
| 财务报表 | 0、1、2、3、4、6、8 | 取数质量、三表、预警和勾稽 |
| 关联交易 | 1、2、3 | 关联方、交易异常和风险评估 |
| 信贷风险提取 | 0、1、4 | 资料、风险点计数与结构化转换 |
| 企业风险预警 | 1、2、3、4、5 | 企业、风险数据、事件、等级及关联风险 |

[step-validation.json](config/rules/step-validation.json) 由 [StepPolicy](src/main/java/com/credit/agent/StepPolicy.java) 校验。默认 `max_corrections=1`（0 或 1），`max_report_corrections=3`（0 至 5）。`summary_target`、`summary_history_limit`、`summary_max` 和 `evidence_max` 控制长度和数量。额外字段、冗余元数据、异常风险线索可配置 `repair` 或 `reject`，资料缺口提示可选 `warn` 或 `ignore`。非核心步骤可按业务需要收紧为 `report_limited`，核心步骤不能降为提示。调整配置后重新构建并重启，新策略使旧断点失效。

| `validation_level` | 执行结果 |
|---|---|
| `passed` | 校验通过。业务状态仍可能是资料不足或不适用 |
| `warning` | 本地处理或提示，不触发整步重试 |
| `step_limited` | 非核心步骤降级，报告通过交付校验后标注待复核步骤，不自动限制整份报告 |
| `report_limited` | 核心步骤降级，报告需人工复核。所有步骤均被系统降级时停止交付 |

核心步骤发生系统降级时，写作提示列出失败步骤，报告及下游交接将可识别的确定性评级、授信决定、建议额度和风险排除结论替换为待核实。独立的事实和红线警示仍保留。可在 `sources.json` 中查看 `failed_core_steps`。仅非核心步骤降级不会触发上述结论限制。

工作台按执行进度展示。已生成可交付报告的节点统一显示“已完成”，单项重查时其他节点显示“已沿用”。业务资料不足仍在步骤和门控中注明。真正的失败、停止、未交付状态保留。完成弹窗不再统计报告限制。可见审计日志使用业务描述，导出的原始审计事件保留校验与降级记录。

[报告限制说明](src/main/java/com/credit/report/ReportLimitations.java) 根据实际核查记录在单项报告末尾生成“调查限制及待核实事项”，列明事项、影响和建议核查内容。资料缺口与分析结论无法核实分别披露，没有事项时不添加该节。仅有分项核查记录的报告在开头明确说明范围。业务报告中仍保留“待核实”字段及上游限制，红线复核独立展示。单项预览、合并 HTML 和 PDF 对历史系统标签做展示转换，不改写历史文件及交接哈希。

任务状态接口和归档摘要的 `agents.<key>.review_steps` 列出系统降级步骤，`limited_agents` 标识报告级受限。单项重查保留其他节点的交接和审计标记。断点仅复用降级前已验证的连续步骤。

### 有限资料下的分析与交付

- 模拟接口的可用字段用于本次演示的计算和分析。先说明事实及其业务影响，再列无法确认的条件。不得仅因模拟标记停止分析，也不得把模拟数据当成真实企业的核验结果。
- [ReportAnalysis](src/main/java/com/credit/report/ReportAnalysis.java) 从本节点实际取得的资料提取独立分析，供写作及必要时补充正文。股权分析区分股东、投资与一般关联线索，保留图谱权重与登记次数。权重不能换算成实际持股比例，最大股东不能单独证明实际控制权。财务分析仅在口径可比时计算营业收入同比，并说明经营现金流方向。没有相应数据时不生成这些推断。
- [报告校验规则](config/rules/report-validation.json) 的 `base.analysis` 检查大量重复缺口但缺少分析、已取得的股东和关联企业未得到展示、无法核查却认定红线未触发等情况。已填写多期数值的表格行不会因行业对标缺失被当作空白行。股权关系用 Markdown 表格展示，无需 Mermaid。规则依据可识别的文字和字段进行检查，无法识别所有语义矛盾。
- 内容问题再次出现时停止无效修订。保留独立取得的事实及核查方向，并将能通过核验的步骤内容纳入分项核查记录。核心步骤未通过时按章节依赖隔离：综合结论、授信决策及标题涉及失败步骤主题的章节写为待核实，其余章节的已取得字段分析、独立评级与红线警示保留，不整篇改写。恢复稿中系统插入的隔离占位说明不计入分析缺口统计。没有取得资料时不编造分析，所有步骤均系统降级时仍停止交付。

### 步骤容错与业务校验

步骤输出依次经过格式约束、Java 结构标准化、证据与事实核验、局部修正或降级。原生结构化输出只约束格式，所有模式共用金额、年度、身份、证据和红线校验。

[上游交接](src/main/java/com/credit/agent/Handoff.java) 为步骤提供精简视图，保留摘要、状态、风险信号和资料缺口，去掉重复的底层引用及财务、业务事实数组。原始交接、写作和审计仍保留完整数据。程序按直接上游路径排序，给可引用步骤分配本次节点内的 `U001` 等编号，并在对应记录的 `ref` 中提供。模型只能选择实际提供的编号。系统降级或跳过的步骤没有编号，没有上游时不提供路径示例。Java 还原并去重后按原路径交付，未知编号和范围外路径仍拦截。

所有智能体先在 Java 中处理可明确识别的格式问题。处理成功的步骤不发起模型修正，也不会导致同组其他检查重新执行。审计事件和 `diagnostics/<节点>/skill_step_*.result.json` 的 `adjustments` 记录本步采用的处理，原始回答单独保留。

| 情形 | Java 处理 |
|---|---|
| 阶段分析的 JSON | 共用解析器，支持说明文字、JSON 代码块和唯一的 `response`、`result`、`data` 或 `step_result` 对象包装。允许外层携带纠错元数据，步骤身份必须匹配，内外层同时携带业务结果或存在多个包装对象时拒绝。多个代码块或相邻的裸对象经解析后内容一致时去重，记录 `json_consensus`。单步可按明确的步骤键或 `step` 排除其他步骤。当前步骤的金额、证据或摘要存在差异时仍要求修正。保留阶段原始回答，`parse_method` 记录解析方式。 |
| 多余的 `step`、`step_id`、`message`、`result_status`、`summary_origin` | 内容与当前步骤、状态和模型来源完全一致才移除，记录对应的 `*_removed`。元数据冲突仍要求修正。无关的额外字段默认移除，记录 `extra_fields_removed`。 |
| 摘要超过建议的 350 字 | 351 至 4000 字记录 `extended_summary`，超过 750 字另记 `long_summary`。原文完整校验并保留给报告和审计，后续步骤历史仅保留前 675 字内的完整句段并标注省略。超过 4000 字要求精简。 |
| 证据引用数量 | `evidence_refs` 提示模型优先选择 1 至 5 项关键依据，Schema 上限由 `model_evidence_max` 控制，默认 12。Java 先检查类型和单项长度，再去重，兼容旧回答的硬上限由 `evidence_max` 控制，默认 40。超过 20 个记 `extended_evidence_refs`，去重记 `evidence_refs_deduplicated`。原始数组最多 160 项，缺失来源和单类事实数组仍最多 20 项。 |
| 财务资料缺口 | 借款余额与到期结构、还款计划等明细分开声明。仅对资料不足、没有风险线索且不含已识别的确定性结论的结果，隔离与已取得科目冲突的独立缺口，记录 `missing_source_isolated` 和原位置。仍保留资料不足状态。摘要、金额和证据冲突仍须修正。 |
| 上游步骤路径 | `upstream/节点/step:数字` 只有在当前直接上游已交付对应 `skill_step:数字` 时才转换，记 `upstream_ref_normalized`。不猜测节点名或步骤序号。 |
| `编号（说明）` 或 `原始路径（编号）` | 记录 `evidence_id_normalized`，仅使用当前请求展示或本智能体已核验且快照未变的历史编号还原证据。说明不能代替事实，路径冲突、未知编号和未交付上游引用仍拒绝。 |
| 步骤未完成或没有可用证据，却给出风险线索 | 记录 `risk_signals_excluded`，隔离不合格线索，保留其余有效线索、经核验的摘要和资料限制。排除的线索不进入报告输入或下游交接。 |

风险逆向的信号识别按 [skill-context.json](src/main/resources/skill-context.json) 读取近三年核心科目及应收账款、其他应收款、存货。步骤提示从 [科目字典](src/main/resources/financial-field-catalog.json) 生成编码映射。发生可定位到年度和科目的事实错误时，修正提示中的复核字段 补充已取快照的名称、年度、编码、状态和金额。模型仍须提供有效证据。零值保留，空值和冲突不能作为可用金额。

[StepValidator](src/main/java/com/credit/agent/StepValidator.java) 统一处理证据编号、接口权限、已取来源和事实。风险线索复用步骤校验结果，只核对新增文本。报告复用步骤引用清单，仍独立检查写作时新增的来源声明与计算口径。

[局部修正](src/main/java/com/credit/agent/StepCorrection.java) 使用独立会话，只发送当前步骤、校验错误、相关证据及被拒绝的回答。结构可用时按字段合并，数组整体替换，合并后重新执行完整校验。无法建立有效对象时提供独立的返回示例，要求重建当前步骤的 JSON。纠错材料与返回协议分开，禁止回显包装字段。原始步骤与修正输出分别保存，`correction_mode` 区分 `none`、`structure` 和 `patch`。

未通过的分析摘要留在复核文件。能独立核验的编号、字段及年度金额可以保留，未经确认的句子和风险线索不进入写作、风险计算或后续交接。报告校验问题与最后草稿的路径写入 `review.json`，通过修订后标记为已解决。交付阻断规则继续优先于降级。金额与原始科目不符、接口标量不一致、企业身份冲突和业务红线仍按原规则处理。资料不足的步骤不能据此认定核验通过。回归用例见 [StepProtocolTest](src/test/java/com/credit/agent/StepProtocolTest.java)、[DeliveryPolicyTest](src/test/java/com/credit/agent/DeliveryPolicyTest.java)、[PriorityRegressionTest](src/test/java/com/credit/agent/PriorityRegressionTest.java)、[StepReuseTest](src/test/java/com/credit/agent/StepReuseTest.java)、[StepToleranceTest](src/test/java/com/credit/StepToleranceTest.java) 和 [EvidenceGuardTest](src/test/java/com/credit/EvidenceGuardTest.java)。

### 报告来源与免责声明

财务报告按模板章节匹配指标名，允许“净资产收益率（归母口径，非扣非）”“有息负债率（中口径说明见后）”“自由现金流（近似）”等明确别名。原始标注移到表后口径说明，数值和评价保留。未知口径、指标缺失、重复或顺序错误仍校验。

[交付规则](config/rules/report-validation.json) 的 `base.metrics` 使用 [MetricConsistency](src/main/java/com/credit/guard/MetricConsistency.java) 校验已取得财报的节点。对有明确年度列的表格和可识别的正文数值，按展示精度核对净利率、净现比、偿债备付率（DSCR）。无明确年份的趋势和数值区间不以首值代替目标年度值。明确起止年份的箭头趋势核对两端，数值个数与逐年跨度吻合时也核对中间年份。另行标明年份的单值仍按对应年份检查。净利率及净现比优先采用归母净利润，缺失时回退净利润。DSCR 按经营现金流净额扣除资本开支后除以应还本息计算。收入下降情景若出现高于基准的 DSCR 且未说明相关假设，或将基准已低于的阈值描述为新突破，要求修正。再次命中转为受限稿，摘要和交接隔离冲突段落。检查依赖已取得的金额及可识别的文本格式，不覆盖任意自然语言、跨报告推理或完整压力情景重算。

来源校验区分产业链术语和智能体来源。行业模板中的独立标题 `### 2.3 上游分析` 不代表引用其他智能体。正文声称依据上游报告、分析结论或具体步骤时，仍核对实际引用记录。

九个智能体共用 [ReportSources](src/main/java/com/credit/report/ReportSources.java)。模型撰写正文，Java 在交付前替换模型生成的来源章节和免责声明，保留财务质量说明、审计状态及签署信息。普通报告和受限稿都执行这一处理。即时报告、归档 Markdown、合并 HTML 和 PDF 使用同一份交付正文。主引擎的独立模拟编辑区仍是演示数据，实际调查披露见主引擎原始报告。

| 来源 | 纳入条件 |
|---|---|
| 接口 | 本节点的 `source_metadata` 标记为 `available`。按需取数仅累计成功取得的接口，预加载按整组返回逐个判断。相同接口只列一次，命中缓存不会新增来源。 |
| 上游分析 | 本次已接收的交接中存在对应步骤，且本节点的有效 `evidence_refs` 引用了 `upstream/<节点键>/<步骤ID>`。老任务可引用 `legacy_report`。上游有交付限制时标注“相关结论待核实”。 |
| 用户材料 | 当前请求确有文本，且步骤明确引用 `user_materials/text`。披露中不复制原文。 |
| 系统计算 | 财务计算结果或按需年度视图具有实际数值指标，单独列为系统计算，不能算作另一家数据提供方。 |

例如，反欺诈仅调用工商接口时只列工商，调用涉诉接口成功后才增加司法来源。风险逆向思维链多次读取财报，只列一次财报接口，可另列系统计算的指标。使用财务接口缓存不代表接收过财务智能体的报告。

声明综合运行模式、供应方 `is_mock` 标记及所引用上游的来源性质，区分模拟、业务接口、混合和来源待核实。查询成功不代表每个字段都有值，也不表示已通过独立核验。失败、未查询或仅获授权的接口不列为已取得来源，缺口仍可在正文中注明。

[交付校验](config/rules/report-validation.json) 的 `base.provenance` 检查正文中的接口归属、错误上游引用、未引用用户材料和来源性质冲突。[来源别名](config/rules/source-aliases.json) 用于识别常见中文表述，新增接口时可同步补充。首次命中默认要求修正，再次命中转为受限稿。明确要求后续补充、建议查询或计划接入的渠道不计作实际来源，同一分句中明确声称已查询、已接入或返回结果时仍核验。“不得声称已查询实时权威数据库”等否定表述仅排除被否定的声明，同句中的肯定声明仍需核验。

当待修订问题只涉及 `base.provenance` 和 `base.metrics` 中的一项或两项且无阻断项时，修订未能解决问题或修订超时后，[ReportSalvage](src/main/java/com/credit/report/ReportSalvage.java) 尝试保留最后一稿的可用正文。按空行和标题分块，隔离冲突块及可能依赖冲突结果的结论，连续表格和列表整块处理。重新生成来源和免责声明并再次执行全部交付规则。只有剩余正文有实质内容且无需阻断或修订时才输出受限稿。阻断项仍阻止交付。

无法局部保留且允许降级时，从步骤记录生成受限稿，按空行拆分摘要，逐段核验并单独检查缺口和风险线索。冲突内容替换为人工复核提示，记录步骤和原因，下游结构化交接同步隔离。受限稿全文再次检查仍冲突时仅交付待复核说明。该检查依赖明确的引用和文本模式，不能验证任意自然语言事实。

排查时可对照 `runs/<调查ID>/diagnostics/<节点键>/sources.json`、同目录的原稿、规范化稿、`*.validation.json` 和任务 `audit.jsonl` 中的 `query_trace`。接口权限及地址仍由数据配置维护。模板、规则和别名文件打包后重启生效，历史报告不自动改写。单项重跑只为重跑节点生成新披露。

### 分支失败与部分交付

步骤全部失效、部分模型调用异常或报告为空时，调度器允许无依赖冲突的分支继续执行。失败节点的下游不会被放行。若有可保留成果，已完成报告写入 `diagnostics/<节点>/partial.md`，任务标为 `partial`。没有可保留成果或遇到其他致命异常时，调查可直接失败。取消本地任务后，远端已发出的模型请求可能仍在处理。

### 企业风险预警

`enterprise_warning` 在五个直接上游完成后执行。七个接口工具均为必要工具，同参查询复用缓存。报告采用[风险预警详细模板](skills/enterprise-risk-warning/references/templates.md)，按证据区分重警、中警、触警与待核实。现有接口未提供独立舆情、税务或官网检索，也不自动穿透查询其他企业。参见[数据来源说明](skills/enterprise-risk-warning/references/data-sources.md)。

企业预警报告有独立的 Java 格式兜底：`Reports.normalizeEnterpriseWarning()` 严格按模板1详细版重排全文，只保留模板六个二级章节；模板外章节（如经营真实性交叉验证、财务健康初步评估）降为三级并入风险趋势分析，正文不丢；企业基本信息表还原为列表，自拟的“已识别风险/潜在风险/资料缺口”不再占用二级章节，关联风险自拟大表转为模板三类关联风险下的列表；“风险预警汇总”和“数据缺口清单”表头固定为模板表头，数据行按列对齐、缺列补“未提供”，事件标题按五类风险分别从“事件 1”编号。生成提示词也同步取消与企业预警模板冲突的三段式自拟标题要求。`warning` 校验组记录章节与表头偏差（只记录不修订）。回归用例见 [EnterpriseWarningFormatTest](src/test/java/com/credit/EnterpriseWarningFormatTest.java)。

## 输出与排查

```text
runs/<调查ID>/
├── audit.jsonl                 # 实际事件、工具执行、步骤状态和报告校验审计
├── summary.json                # 调查完成或失败摘要
├── job.json                    # HTTP任务参数、业务编号、状态与产物索引
├── redline-review.json         # 规则计算、报告判断、证据与缺失项
├── handoffs/<节点>.json        # 供下游使用的结构化交接结果
├── checkpoints/<节点>.json     # 满足保存条件时写入的续跑断点
├── diagnostics/
│   ├── team-board.json         # 官方任务板状态快照
│   └── <技能节点>/
│       ├── http-attempts.jsonl  # 每次底层 HTTP 尝试的状态码、耗时、阶段与是否可重试
│       ├── model-calls.jsonl    # 每次模型调用的槽位等待、耗时、HTTP 次数、重试与 Token
│       ├── skill_step_*.review.json # 未核验摘要、失败原因及独立保留的证据路径
│       ├── review.json         # 报告草稿复核索引与解决状态
│       ├── isolated.json       # 局部保留原稿时隔离的正文块编号与原因
│       ├── fallback.md         # 局部保留原稿或按步骤记录生成的受限稿
│       ├── partial.md          # 部分交付时保留的分支报告
│       ├── skill_step_*.result.json
│       ├── skill_step_*_*.raw.md
│       ├── attempt_*.raw.md
│       ├── attempt_*.normalized.md
│       └── attempt_*.validation.json
└── reports/
    ├── live/
    │   ├── industry.md          # 智能体一完成即写盘的单技能报告
    │   └── 其他技能报告.md
    ├── <企业ID_年度_时间>/
    │   ├── industry.md
    │   ├── financial.md
    │   └── 其他技能报告.md
    └── <企业ID_年度_时间>.html
```

关联交易报告诊断文件使用 `rp_attempt_*` 前缀。失败任务可能只有审计、诊断与失败摘要，未产生最终报告。

遇到问题先查看服务端终端、对应调查的 `audit.jsonl` 及技能诊断；模型回复原文与校验错误均保存在诊断目录。常见情况包括：

| 情况 | 检查项 |
| --- | --- |
| 缺少模型配置 | `LLM_BASE_URL`、`LLM_MODEL`、`LLM_API_KEY` 是否非空；修改配置后重启服务 |
| HTTP 连接失败、超时或 502 | 从运行本项目的机器检查内网模型地址、端口、鉴权与服务状态；对照 `diagnostics/<节点>/http-attempts.jsonl`、`model-calls.jsonl` 及 `summary.json` 的 `model_capacity.slot_wait_ratio` 判断是排队、重试还是模型生成慢 |
| 进入步骤前取数失败 | 查询工具事件中的状态、异常和数据源返回 |
| 报告持续修正未通过 | 对照 `*.validation.json` 和 `*.raw.md`，检查真实缺失项与模板格式 |
| 年度不存在 | 使用当前模拟数据中的 2022—2025，或修改数据提供层接入实际年度 |
| 其他电脑无法访问网页 | 检查 `--host` / `SERVER_HOST`、内网连通性，以及 `PUBLIC_BASE_URL` 是否为浏览器可访问地址 |
| 修改代码或 CSS 后没有变化 | 重新 `./build.sh`，重启 Java 服务并刷新页面 |

Agent 执行上下文和团队存储仍在内存中；HTTP 任务元数据已持久化，服务重启可恢复本版本保存的任务展示与报告访问，未完成任务会标记中断，不会继续执行。历史输出文件会保留，可直接打开已保存的 HTML 报告。已生成的 HTML 内嵌样式，更换 JAR 不会自动重渲染历史文件。

## 内网离线部署

已构建后，最小运行文件为：

```text
部署目录/
├── run.sh
├── .env                       # 配置模型连接，也可使用环境变量
├── lib/                       # 保留全部随项目提供的 JAR
├── config/                    # .env显式指定配置路径时携带
│   └── data-provider.internal.json
├── target/
│   └── credit-analysis.jar
└── runs/                      # 自动创建，运行用户需要写权限
```

网页、CSS、技能文档、报告模板和模拟 JSON 均已打包到 JAR，不依赖公网 CDN。部署运行不需要 Python、Node.js 或 Maven，也不需要复制临时测试用的 JDK 下载目录。内网机器自行安装 JDK 17 即可。

若要在目标机器重新编译，还需带上源码、`build.sh`、`copy-resources.sh`、`config/`、`src/main/resources/` 及 `skills/` 目录。本项目的脚本面向 Bash；Windows 可使用相应 Shell，或直接通过 Java 启动（类路径分隔符为 `;`）：

```powershell
java --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED -Dfile.encoding=UTF-8 -cp "target/credit-analysis.jar;lib/*" com.credit.Main --env-file .env
```

## 开发与测试

```bash
chmod +x test-progress.sh
./test-progress.sh
```

脚本使用 Java 17 编译目标，运行只读问答与引用隔离检查、数据门禁与步骤契约检查、财务报告保留验证、九技能 SDK 本机模型替身测试，以及前端渲染和事件顺序测试。需要 Node.js 运行前端测试，并允许测试进程监听本机临时端口；不需要真实模型密钥。

测试已纳入提交门禁：仓库提供 `.githooks/pre-commit`（执行 `git config core.hooksPath .githooks` 启用），涉及 `src/`、`config/`、`pom.xml` 或 `*.sh` 的提交会自动运行 `./test-progress.sh`；`.github/workflows/tests.yml` 在 push / pull request 时执行同一脚本。`ValidationRegressionTest` 通过 `src/test/resources/validation-regressions.json` 固化了 2026-12 调查中的 17 条步骤校验失败样例，规则被放宽时会直接失败。

涉及恢复和异常路径的测试可重点查看 `RecoveryTest`、`FailureFinalizationTest`、`RequiredToolsTest`、`StepEvidenceFeedbackTest` 和 `LiveReportTest`。本机替身测试无法验证真实模型和网关的兼容性。

开发入口（包结构按职责分层，均为 `src/main/java/com/credit/` 下的真实 package）：

| 包 / 文件 | 职责 |
| --- | --- |
| `Main.java` | 启动 JDK 内置 HttpServer，通过显式路由表分发请求。提交和续跑共用 JobService.Submission，事件流由 SseApi 处理 |
| `web/` | `Cli`（一次性命令）、`Route`/`RouteTable`/`WebRoutes`（显式路由）、`JobApi`/`ReportApi`/`LibraryApi`/`QaApi`/`SseApi`/`StaticApi`（按资源分组）、`WebContext`、`HttpResponses`、`ReportViews` |
| `job/` | `Job`（任务数据）、`JobStore`（元数据原子保存/恢复）、`JobRunner`（并发队列/超时/取消）、`JobService`（生命周期/断点续跑/SSE）、`RunRetention`（`runs/` 保留与归档） |
| `pipeline/` | `Analysis`（调查入口与合并报告）、`AgentTeamPipeline`（官方任务板适配）、`Workflow`（读 `config/workflow.json`） |
| `agent/` | `Agents`、`AgentScopeAgent`、`SkillExecution`、`Toolbox`、`Checkpoint`、`ModelContext`、`Skills`、`SkillContextPlan` |
| `guard/` | `EvidenceGuard`、`Validators`、`Revisions`（修订停滞检测）、`ConfigCheck`（启动一致性门禁）、`JsonSchemaValidator` |
| `data/` | `DataProvider`、`BusinessDataClient`、`BusinessFacts`、`FinancialFacts`、`Indicators`、`InterfaceAdapters`、`InterfaceContracts` |
| `report/` | `Reports`（报告整理和 HTML 渲染）。历史报告需要重建时，ReportViews 使用当前报告标签页布局，忽略旧页眉时间戳，保留原始归档。`ReportSources`（来源、声明和一致性校验）、`PdfReports`（中文 PDF）、`RedlineReview`（风险规则计算与报告判断汇总） |
| `library/` | `LibraryStore`（项目资料库持久化）、`InvestigationQa`（只读问答）、`QaMarkdown` |
| `support/` | `Support`（请求校验/资源加载，支持 `--resources-dir` 热加载）、`AuditTrail`（事件序列/审计/SSE）、`ModelRuntime` |
| `src/main/resources/app.js` + `src/main/resources/js/` | 原生 ES module 前端入口与按阶段拆分的 state/进度/执行/复核/资料库模块 |
| `src/main/resources/qa.js` | 可拖动全局问答窗口与任务隔离对话 |

技能文档以 `skills/` 下的九个技能目录为唯一维护来源，不再维护 `src/main/resources/skills/` 副本或根目录副本。修改技能的 `SKILL.md`、`assets/*.md` 或 `references/*.md` 后，运行 `./build.sh` 并重启服务即可生效。

各技能模板保留 `## 数据来源` 和 `## 免责声明` 的章节位置，禁止预填固定接口清单或假定存在上游报告。Java 按[报告来源与免责声明](#报告来源与免责声明)填充。模板结构、动态来源及端到端交付分别由 `ReportTemplateFormatTest`、`ReportSourcesTest` 和 `CreditIntegrationTest` 覆盖。

`build.sh` 与测试脚本通过 `copy-resources.sh` 将这些文件复制到临时构建目录的 `skills/`；Maven 通过资源配置打包到相同路径（建议使用 `mvn clean package`）。运行时继续从 JAR 内读取技能，不依赖启动目录，也不要求部署时携带源码 `skills/` 目录。溯源、测试与旧脚本不作为技能运行资源打包。

其余运行时资源仍维护在 `src/main/resources/`（`src/main/resources/web/` 重复副本已删除，静态资源只保留根目录一份）。

技能依赖与执行方式维护在 `config/workflow.json`：节点 `execution` 决定取数模式，`strategy` 选择执行策略，顶层 `tool_labels` 提供工具中文名。全部节点的工具清单统一在 `config/data-provider.internal.json` 的 `providers.<key>.allowed_tools` 中维护。调整依赖时先修改工作流配置。新增或停用节点还要检查技能资源、接口映射、模板、校验器及前端展示。财务数据及兼容的报告路径根据执行策略确定。`build.sh`、`copy-resources.sh` 与 `pom.xml` 会把它打包为 classpath 的 `workflow.json`。启动时 `Workflow` 校验必填字段、重复 key、未知上游、停用依赖、循环依赖与工具标签；`ConfigCheck` 再校验 workflow ↔ data-provider ↔ `skill-context.json` ↔ `validator-specs.json` ↔ `contracts.json` 等跨文件引用，配置漂移直接启动失败。`Checkpoint` 指纹已包含 `workflow.json`，技能配置变化不会复用旧断点。

证据校验规则集中在 `config/rules/evidence-guard.json`，带 `version` 字段；别名、`MISSING/PREFIX/MONEY/DATE/FIELD` 正则、排除词与金额单位换算都在该文件中维护。启动期 `ConfigCheck` 用 `config/schemas/` 下的 Schema 校验 `business-mapping.json`、`rules/contracts.json`、`quality.json`、`skill-context.json`、`validator-specs.json` 与证据规则，再做跨文件引用校验；结构漂移直接启动失败。

开发时可加 `--resources-dir src/main/resources` 启动（`./run.sh --resources-dir src/main/resources`）：`Support.resource()` 优先读取源码目录中的文件，修改 CSS / JS / HTML 后刷新页面即可生效，无需重新 `build.sh` 和重启；目录中不存在的资源（如打包后的技能文档）自动回退到 classpath。生产环境不带该参数时仍只从 JAR 读取。规则与 Schema 位于 `config/`，修改后需重新 `build.sh` 才会打包进 JAR，不使用热加载。

当前启用 9 个技能，14 个准备或分析阶段，保留 70 项检查要求。查看旧任务时，工作台事件和合并报告页面按当前启用节点展示；历史原始报告文件和完整审计记录保留，不会因技能调整被改写。

### 真实业务数据接口

已支持保留现有技能工具、通过统一 HTTP 客户端与独立业务适配方法接入内网数据。默认仍为 Mock。
当前配置统一维护在 `config/data-provider.internal.json`，默认 `DATA_PROVIDER_MODE=mock`，本版依据六份Excel的第二工作表补齐50项入参和382项唯一出参定义；主引擎继续使用七个接口。发票返回的购销金额可补充资金流请求，字段类型与已知默认值按文档适配；外层HTTP协议与鉴权仍须联调确认。字段中文说明和接口入参见配置的 `request_field_notes`、`field_descriptions`；POST 调查请求的供应商参数使用 `interface_params`，见 `config/investigation-request.example.json`。只支持扁平的 `interface_params`。本地 Mock 使用 `mock_request_defaults` 和模拟文件。Real 独立读取每个接口的 `request_constants`，仅在网关将 `response` 返回为字符串时二次解析。财报使用 `FINANCIAL_GATEWAY_URL`，其余六个接口使用 `INTERFACE_GATEWAY_URL`。同任务共享相同接口和请求参数的响应。
确认真实契约、更新对应映射并补齐地址/鉴权后，才可切换 `DATA_PROVIDER_MODE=real` 并重启服务。详见 [真实接口配置接入](docs/真实接口配置接入.md)。


必要工具的执行策略和各技能默认配置见 [按步骤取数改造说明](docs/按步骤取数改造说明.md)。必要工具成功后将结果交给模型；失败则传递 required_tool_failures 供如实说明，企业身份不匹配和取消仍中止。其余允许工具不自动查询，最终任务异常规则不变。
