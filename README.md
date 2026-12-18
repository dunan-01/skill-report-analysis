> 本版接口更新详见 [Sheet2接口修改清单](docs/Sheet2接口修改清单.md)，原业务数据来源与技能步骤保留。

# 企业尽调分析工作台（Java 17 / AgentScope）

本项目通过九个技能开展企业尽调分析，支持网页操作、实时步骤与审计展示，以及 PDF 下载和合并 HTML 报告展示。当前实现为 Java，构建与运行不需要 Python。

当前使用 AgentScope Java **2.0.4**。官方 `ReActAgent` 承担模型推理和工具调用，官方 `LocalTeamClient` 管理团队任务板、依赖与任务状态；项目自己的 `AgentTeamPipeline` 负责固定九技能流程的创建、执行驱动、线程池和结果交接。当前没有直接使用一个名为 `TeamPipeline` 的 Java 官方类。

## 当前能力与边界

- 支持 Java 17；构建脚本、Maven 配置和测试脚本均以 Java 17 为目标。
- 内网存在兼容模型接口时，可以执行完整智能体调查，无需访问公网。
- 没有模型接口时，可以使用离线预览验证九技能依赖、模拟数据和报告输出。
- 默认使用打包的 `mock/interfaces/*.json`，按七个共享接口的 `request`/`response` 模拟响应组装各技能材料。现已支持配置真实业务接口；须完成接口地址、鉴权和字段适配才能查询内网数据。仅输入真实企业名称不会自动接通外部数据库。
- 用户材料目前仅支持不超过 10000 字的文本。尚未实现 PDF、Word、Excel、图片上传与解析；把文件放进目录不会自动读取。
- 默认监听 `127.0.0.1`；可通过 `--host` 或 `SERVER_HOST` 配置内网监听，通过 `PUBLIC_BASE_URL` 配置信贷系统浏览器可访问的工作台地址。
- 同一服务同时只允许一个完整调查任务运行，任务内部按依赖并行或串行执行技能。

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
```

| 参数 | 说明 |
| --- | --- |
| `LLM_BASE_URL` | 模型接口基础地址，通常填写到 `/v1`；程序请求 `/chat/completions`，也兼容配置完整的该端点地址 |
| `LLM_MODEL` | 内网接口支持的实际模型名称 |
| `LLM_API_KEY` | 内网接口密钥；完整调查模式要求此项非空 |
| `LLM_STREAM` | `true` 或 `false`，默认 `false` |

接口必须支持 `tools/function calling`。步骤结构化结果使用 SDK 的 `generate_response` 工具机制，当前不要求模型端支持原生 `response_format`。仅支持普通文本对话的接口不足以运行当前完整流程。

环境变量覆盖 `.env` 中的同名配置。密钥由服务端读取，不在网页填写。离线预览不需要模型密钥。

### 3. 启动网页

```bash
./run.sh
```

打开：<http://127.0.0.1:8000>

填写企业 ID、企业名称、财报年度、调查场景、操作人和可选文本材料，选择：

- **智能体调查**：通过内网模型运行全部技能的业务步骤和报告撰写。
- **离线预览**：不调用模型，使用模拟数据生成本地预览。

当前模拟财报数据支持 **2022—2025** 年度，首次验证建议填写 `DEMO001` 和 `2025`。年度需存在于当前数据中。

自定义端口和输出目录：

```bash
./run.sh --port 8001 --runs-dir ./runs
```

指定其他配置文件：

```bash
ENV_FILE=/path/to/project.env ./run.sh
```

### 网页结果展示顺序

网页按“调查录入 → 流水线执行 → 红线复核 → 报告产出”分四个阶段展示。流水线成功后停留在执行页，点击“下一步：红线复核”查看 D1–D7，再点击“下一步：报告产出”查看报告；支持返回上一步。项目资料库入口位于阶段导航条中“报告产出”旁，不属于调查阶段，任何阶段或尚无任务时都可切入。

### 项目资料库（常驻入口，服务端持久化）

点击导航条“项目资料库”切到整页视图，点“返回工作台”回到原调查页面；数据从 `GET /api/library` 读取，保存在服务端的 `runs/library.json`，刷新、重启服务或更换设备仍可查看。资料库表格展示客户名称、产品、申请金额、期限、资金用途、最近入库、运行次数、报告份数、数据口径和状态，支持按客户名称搜索、按产品筛选。点击报告份数打开原调查的合并报告，点击客户名称回到对应调查工作台。同一客户同一产品再次产出报告时记入同一次项目的下一次运行；同一调查 ID 重复归档不会重复计入运行。

资料库只保存报告索引与跳转链接，报告正文仍在各自 `runs/<id>/` 目录，不复制文件。客户名称、报告期、场景和报告份数由服务端在任务成功时写入；申请金额、期限、资金用途、数据口径来自录入页“授信项目信息”，提交任务时经 `POST /api/library/fields` 按 jobId 登记到服务端，不参与调查分析。资料库是只读展示，不重跑调查、不修改报告或审计、不代表授信审批；服务端接口、报告产物和多任务访问边界保持不变。

红线复核默认用七行紧凑总览展示全部状态和简要判断；点击每项“查看依据”展开完整判断、红线条件、核查依据和原文。右侧说明合并为默认折叠的说明栏。报告内的技能切换使用按文字宽度排列的普通标签按钮。

红线复核仅从已有尽调报告汇总明确的判断并展示原文依据，不新增模型调用或业务节点，不执行征信授权、人工审批或授信放行。未提及、资料不足或互相矛盾的结果保持待核实；“报告列示未触发”不等同人工核验通过。离线预览七项均为待核实。

报告仍在原有九技能流程中生成；新增的是展示顺序，不会等点击下一步才重新调用模型写报告。红线展示数据保存为 `runs/<调查ID>/redline-review.json`，成功任务的状态 API 通过 `redline_review` 返回。

### 全局只读问答

工作台右下角的“全局问答”可在执行、红线复核和报告阶段使用。入口与窗口标题栏都支持拖动；也可聚焦后按 `Alt + 方向键` 移动，按 `Esc` 收起窗口。手机端会限制在屏幕范围内。

问答回复支持标题、加粗、列表、引用、代码和表格排版。原始 HTML 会转义，回答正文中的图片和外部链接仅显示文字；原文出处仍通过调查专属链接打开。

问答只读取当前调查目录中的已校验报告、已完成业务步骤摘要、D1–D7 展示结果及报告交付失败诊断。调查未完成时显示实际已生成的资料数量，并保留“模拟数据”“资料不足”“待核实”等限制。失败报告正文和模型原始回复不作为已交付报告使用。按当前问题优先检索相关片段，跨技能分配资料范围，上一轮问题只用于明确的追问。引用可展开并打开原文；未覆盖的问题明确说明依据不足。

完整调查模式使用同一套 `LLM_*` 配置，通过独立 AgentScope Agent 回答，只有结构化回答工具，不注册业务工具。模型使用本次检索资料的短编号引用，由服务端附上可核对的原文片段，兼容结构化结果和带明确来源编号的文本回复。若模型额外返回摘录，该摘录仍须与原文匹配。引用无效或模型不可用时，按当前问题直接分点展示相关风险、资料缺口或失败记录；没有对应资料则明确说明，不再仅展示通用提示和链接。离线预览模式始终只检索原文，不调用模型。

问答不重跑调查、不取新数据，不修改报告、步骤结果、红线文件或调查审计。对话保存在当前页面内存，切换调查会隔离对话，刷新页面后清空。未增加数据库或部署组件。

只读问答接口：

| 请求 | 用途 |
| --- | --- |
| `GET /api/jobs/{id}/qa/context` | 当前调查可解读资料数量与范围 |
| `POST /api/jobs/{id}/qa` | 提问，JSON 为 `{"question":"当前主要风险是什么？","history":[]}` |
| `GET /api/jobs/{id}/qa/sources/{source_id}` | 回答所引用的当前调查原文片段 |

`history` 可省略，最多6条 `user` / `assistant` 消息。问题最多2000字；回答返回 `answer`、安全渲染的 `answer_html`、`citations`、`answer_mode`、`notice` 和本次范围快照。接口沿用现有服务的调查访问边界，服务重启后可恢复本版本保存的任务展示记录，执行中断不会自动重跑。

### 报告页与 PDF 下载

报告产出阶段直接展示报告，不再显示顶部任务状态、企业概览和事件接收提示。返回红线复核、打开合并报告以及所有下载按钮位于报告预览下方。下载提供八份技能 PDF 和包含九个技能的合并 PDF，不再显示 Markdown 下载入口。

PDF 按需从已有报告导出，不调用模型，不改写原始报告、调查结果或审计文件。由 Java PDFBox 生成，支持中文嵌入字体、A4 分页、表格换行及跨页重复表头。PDF 的纸张排版与网页不同，报告正文、数值及口径说明沿用原文。Java 17 内网运行不需要 Python、Chrome 或系统字体安装。

| 接口 | 用途 |
| --- | --- |
| `GET /api/jobs/{id}/pdf/all` | 下载九技能合并 PDF |
| `GET /api/jobs/{id}/pdf/financial` | 下载财报 PDF |
| `GET /api/jobs/{id}/pdf/{技能key}` | 下载指定技能 PDF |

成功任务状态中的 `pdf_reports` 提供上述地址。尚未完成的任务返回409；并发导出繁忙时返回429。原有 `reports` 接口保留用于网页展示及兼容，报告内部仍以 Markdown 归档，不影响现有模型写作和交付校验流程。

离线部署请保留 `lib/pdfbox-app-3.0.8.jar`。中文字体和 SIL OFL 许可证位于 `src/main/resources/fonts/`，已随构建打包进 JAR；字体及 Java 依赖均无需在内网临时下载。

## 信贷系统接入：传参后返回调查工作台

信贷系统后端调用风控引擎的 `POST /api/jobs`。引擎先保存任务记录，再交给后台执行，立即返回 `job_id` 和 `workbench_url`。信贷系统保存这两个值，客户经理直接打开工作台地址或在 iframe 中展示；页面从地址绑定的任务读取参数和进度，无需再次填写企业信息，关闭页面不会停止后台调查。

### 内网地址配置

保留现有 `LLM_*` 模型配置，在 `.env` 中增加：

```dotenv
SERVER_HOST=0.0.0.0
PUBLIC_BASE_URL=http://risk-engine.internal:8000
```

启动：

```bash
./run.sh --port 8000
# 也可使用 ./run.sh --host 0.0.0.0 --port 8000
```

`PUBLIC_BASE_URL` 必须是客户经理的浏览器实际可访问的服务根地址，不能填写 `0.0.0.0`。经反向代理访问时填写网关的外部根地址，例如 `https://risk.internal.example`，由网关将 `/`、`/workbench/`、`/api/` 和静态资源转发到本服务。当前使用独立服务根路径，不支持在该配置中填写 `/risk/` 等路径前缀。留空时按直连请求的 `Host` 返回 HTTP 地址，不自动信任转发头。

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
| `company_name` | 企业名称，建议传入，最多200字 |
| `report_period` | 必填，四位年度字符串，如 `"2025"` |
| `scenario` | 必填，调查场景，如 `"贷前尽调"` |
| `operator` | 必填，客户经理或发起人的标识 |
| `mode` | 可省略，默认 `agentscope`，调用模型；联调不调用模型时显式填 `offline` |
| `user_materials` | 可选，已有材料的纯文本，沿用现有格式；整个请求体仍限制16KB |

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
- 信贷系统后端也可 `GET status_url` 查询 `queued`、`running`、`succeeded`、`failed`。成功结果中的 `reports` 提供报告路径，`redline_review` 提供现有红线汇总。
- 相同 `request_id`、相同参数重复提交返回 **HTTP 200**、`reused: true` 和原任务地址，不重复执行。参数改变返回 **409**。需要重新调查时使用新的 `request_id`，不要重复使用旧请求编号。
- 保持现有单任务运行限制：另一项调查进行中时，新请求返回 **409**，不会创建一个未执行的新任务；由信贷系统稍后重试。
- `request_id` 不是企业 ID。同一家企业不同年度、不同场景或重新调查，应使用不同请求编号。

信贷系统从后端发起 HTTP 请求，不需要为这条调用配置浏览器 CORS。iframe 展示与统一身份认证、访问权限按实际内网网关方案接入；本次没有新增 SSO 协议或回调通知，信贷系统可使用状态查询接口。

### 地址与服务重启

从本版本开始创建的 HTTP 任务保存 `runs/<job_id>/job.json`，记录请求参数、业务请求编号、状态和相对产物路径，不记录模型密钥。工作台进度、报告和问答接口可在服务重启后通过相同 `job_id` 恢复访问，重复请求识别也会恢复。部署时保留同一个 `runs/` 目录。

重启前尚未完成的任务会明确标记为失败并说明中断原因，不会自动重跑模型或续接内存中的 Agent；重新调查须由信贷系统使用新的 `request_id` 发起。旧版本只有报告文件、没有 `job.json` 的历史目录不自动导入为 HTTP 任务。

## 命令行运行

### 无模型的离线预览

```bash
./run.sh --cli \
  --company-id DEMO001 \
  --company-name 示例制造股份有限公司 \
  --report-period 2025 \
  --scenario 贷前尽调 \
  --operator tester \
  --mode offline
```

离线模式仍执行九节点依赖流程，但将 70 个模型业务步骤明确标记为跳过。生成内容是模拟数据预览，不代表已经完成模型调查或风险核验。

### 使用内网模型执行完整调查

配置好 `.env` 后：

```bash
./run.sh --cli \
  --company-id DEMO001 \
  --company-name 示例制造股份有限公司 \
  --report-period 2025 \
  --scenario 贷前尽调 \
  --operator tester \
  --mode agentscope \
  --user-materials '本次需要重点关注的企业背景、材料摘要或风险事项'
```

CLI 默认模式为 `agentscope`。可用 `--runs-dir` 指定输出目录；默认 `runs/` 相对于启动进程的当前工作目录。

## 调查执行流程

```text
提交并校验调查参数
  → 创建调查 ID、审计记录和九技能任务板
  → 领取依赖已满足的技能任务
  → 为当前技能创建 Toolbox 和分析 ReActAgent，注册工具
  → 程序真实执行必需的数据准备工具
  → 确认数据准备成功
  → 按 SKILL.md 定义逐步调用分析 Agent
  → 创建独立报告 Agent，传入模板和分析资料快照
  → 生成报告、规范化、校验及必要修正
  → 将通过校验的报告写回任务板，放行下游
  → 九技能完成后归档 Markdown、合并 HTML 和调查摘要
```

### 九技能依赖与业务步骤

| 节点 | 技能 | 必需直接上游 | 步骤数 |
| --- | --- | --- | --- |
| `industry` | 行业分析 | 无 | 10 |
| `risk_evidence` | 风险逆向思维链 | 无 | 6 |
| `verification` | 反欺诈多模态交叉验证 | 无 | 7 |
| `due_diligence` | 尽调主引擎 | 行业分析 | 10 |
| `equity` | 股权穿透及关联方分析 | 尽调主引擎 | 10 |
| `financial` | 财务报表深度分析 | 股权穿透及关联方分析 | 10 |
| `related_party` | 关联交易识别与风险排查 | 财务报表深度分析 | 4 |
| `risk_extraction` | 信贷风险结构化提取 | 财务报表深度分析 | 7 |
| `enterprise_warning` | 企业风险预警分析 | 关联交易、风险提取、交叉验证、风险逆向 | 6 |

共 70 个业务步骤。前三个节点并行启动；行业报告通过后即可启动尽调，不等待与其无依赖的节点。

### 按 Skill 步骤调用数据工具

源码注册位置、调用链及专用技能差异见 [工具注册与调用流程](docs/工具注册与调用流程.md)。

七个通用技能（行业、风险逆向、交叉验证、尽调主引擎、股权穿透、风险提取）使用按需工具，不再在启动时执行 `query_skill_data`。每一步都开放该技能 allowed_tools 中的工具，程序先执行 required_tools，再由模型根据用户材料、上游报告、此前步骤与已查询数据决定是否补充查询。没有合适来源时返回资料不足或未执行，不要求每个接口都调用。最终报告撰写阶段不再追加查询。

| 工具 | 实际数据接口 |
| --- | --- |
| `query_business_info` | 元素工商 |
| `query_equity_graph` | 元素图谱 |
| `query_financial_data` | 财报信息 |
| `query_invoice_data` | 发票原始数据 |
| `query_fund_flow` | 人行资金流汇总指标，不含逐笔流水 |
| `query_internal_related_flags` | 行内关联名单命中标志，不含名单明细 |
| `query_litigation` | 法海涉诉 |

配置位置是 `config/data-provider.internal.json`：`tools` 定义工具的接口与说明，`providers.<key>.allowed_tools` 定义技能可用范围，`required_tools` 是其子集、定义模型分析前由程序确保尝试一次的必要查询；工具不绑定具体步骤，模型根据当前步骤需要自主选择。`providers.<key>.calls` 保留接口字段映射和离线组包兼容用途；在线通用工具每次只执行所选接口的映射，不会遍历整组接口。`endpoints` 的请求、响应、Mock 文件和字段契约继续复用。

例如尽调主引擎可以在需要核实主体时查询工商，需要排查司法风险时查询涉诉；由模型结合当前步骤和已有证据决定查询时机，不按步骤编号限制。没有行业外部接口时不补造行业数据库查询。

同一次调查共享按接口和实际请求参数缓存的响应。`request_from_endpoint` 依赖在按需查询时补齐；信贷显式提供对应参数时不为该参数追加前置查询。审计工具事件归属实际 Skill 步骤，`query_trace` 标明本次及前置接口是查询（`interface`）还是缓存复用（`cache`）。

财务分析与关联交易两个专用技能继续使用原工具与前置准备流程；离线预览仍可加载模拟组包，但步骤标记为未执行模型分析。调查入口不再统一预查财报。Mock 与 real 的在线模式共用按需执行逻辑，失败处理保持原有规则。

### 步骤结果与报告交付

- 各步骤返回结构化状态、业务摘要和证据引用，支持完成、资料不足、不适用三种结果。
- 步骤格式不符合契约时最多修正一次；仍不符合则该技能失败。
- 最终报告使用独立 Agent 会话，接收步骤结果及数据快照。财务快照限制为目标年度及以前最近三个可用年度。
- 报告交付校验未通过时持续修正，不设次数上限。每轮等待 1 至 10 秒，使用原始资料、上一稿和校验问题重新撰写，不重复执行业务步骤。模型调用异常、空响应或任务中断会退出。持续未通过会继续消耗模型额度和诊断存储空间。
- 工作台右侧十步门控在全部智能体完成后统一展示尽调主引擎的步骤结果。此前仅展示检查内容，单个智能体的执行详情可在中栏实时查看。
- 报告通过交付校验后才完成团队任务并解锁下游。交付成功不表示企业无风险或缺失资料已经核验。
- 技能最终失败会使完整调查失败，并取消其余未完成任务。
- 最终合并 HTML 是八份报告的页面组织，不额外调用一个综合分析 Agent。

## 输出与排查

```text
runs/<调查ID>/
├── audit.jsonl                 # 实际事件、工具执行、步骤状态和报告校验审计
├── summary.json                # 调查完成或失败摘要
├── job.json                    # HTTP任务参数、业务编号、状态与产物索引
├── redline-review.json         # D1–D7 只读展示结果及报告原文依据
├── diagnostics/
│   ├── team-board.json         # 官方任务板状态快照
│   └── <技能节点>/
│       ├── skill_step_*.result.json
│       ├── skill_step_*_*.raw.md
│       ├── attempt_*.raw.md
│       ├── attempt_*.normalized.md
│       └── attempt_*.validation.json
└── reports/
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
| HTTP 连接失败、超时或 502 | 从运行本项目的机器检查内网模型地址、端口、鉴权与服务状态 |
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
├── .env                       # 完整智能体调查需要；离线预览可不配置
├── lib/                       # 保留全部随项目提供的 JAR
├── config/                    # .env显式指定配置路径时携带
│   └── data-provider.internal.json
├── target/
│   └── credit-analysis.jar
└── runs/                      # 自动创建，运行用户需要写权限
```

网页、CSS、技能文档、报告模板和模拟 JSON 均已打包到 JAR，不依赖公网 CDN。部署运行不需要 Python、Node.js 或 Maven，也不需要复制临时测试用的 JDK 下载目录。内网机器自行安装 JDK 17 即可。

若要在目标机器重新编译，还需带上源码、`build.sh`、`copy-resources.sh`、`config/`、`src/main/resources/` 及根目录的九个技能目录。本项目的脚本面向 Bash；Windows 可使用相应 Shell，或直接通过 Java 启动（类路径分隔符为 `;`）：

```powershell
java --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED -Dfile.encoding=UTF-8 -cp "target/credit-analysis.jar;lib/*" com.credit.Main --env-file .env
```

## 开发与测试

```bash
chmod +x test-progress.sh
./test-progress.sh
```

脚本使用 Java 17 编译目标，运行只读问答与引用隔离检查、数据门禁与步骤契约检查、财务报告保留验证、九技能 SDK 本机模型替身测试，以及前端渲染和事件顺序测试。需要 Node.js 运行前端测试，并允许测试进程监听本机临时端口；不需要真实模型密钥。

2026-12-07 已使用真实 **Temurin JDK 17.0.21.1（macOS ARM64）** 完成编译、回归测试，以及网页启动、当时版本离线调查、报告下载、审计与 SSE 接口验证。AgentScope 模型协议通过本机替身验证，尚未与用户内网模型做实际联调。

开发入口：

| 文件 | 职责 |
| --- | --- |
| `src/main/java/com/credit/Main.java` | 网页服务、信贷系统调查提交与工作台地址、CLI、报告和事件接口 |
| `src/main/java/com/credit/PdfReports.java` | 从已有报告生成单技能及合并中文 PDF，不修改调查产物 |
| `src/main/java/com/credit/JobStore.java` | HTTP任务元数据原子保存、任务恢复及中断标记 |
| `src/main/java/com/credit/Support.java` | 九技能节点与依赖、请求校验、公共方法 |
| `src/main/java/com/credit/Analysis.java` | 调查入口、最终归档与合并报告 |
| `src/main/java/com/credit/AgentTeamPipeline.java` | 官方任务板适配、任务执行驱动与结果交接 |
| `src/main/java/com/credit/Agents.java` | 当前技能的提示词、分析与报告 Agent、交付校验 |
| `src/main/java/com/credit/AgentScopeAgent.java` | 官方 ReActAgent、工具注册、专用技能前置取数和审计包装 |
| `src/main/java/com/credit/SkillExecution.java` | 70 步解析与执行、结构化结果、写作资料快照 |
| `src/main/java/com/credit/Toolbox.java` | 工具 Schema、业务分派与数据准备门禁 |
| `src/main/java/com/credit/DataProvider.java` | Mock/真实接口统一入口、独立业务适配方法与任务内快照 |
| `src/main/java/com/credit/Indicators.java` | 财务指标的确定性计算 |
| `src/main/java/com/credit/InvestigationQa.java` | 当前调查资料检索、独立只读问答、原文引用核对 |
| `src/main/resources/qa.js` | 可拖动全局问答窗口与任务隔离对话 |
| `src/main/java/com/credit/RedlineReview.java` | 已有报告的 D1–D7 只读结果提取，缺失或冲突保持待核实 |
| `src/main/java/com/credit/Reports.java` | 报告整理、交付规则与 HTML 渲染 |
| `src/main/java/com/credit/AuditTrail.java` | 事件序列、审计落盘与 SSE 所需记录 |

技能文档以根目录的九个技能目录为唯一维护来源，不再维护 `src/main/resources/skills/` 副本。修改技能的 `SKILL.md`、`assets/*.md` 或 `references/*.md` 后，运行 `./build.sh` 并重启服务即可生效。

`build.sh` 与测试脚本通过 `copy-resources.sh` 将这些文件复制到临时构建目录的 `skills/`；Maven 通过资源配置打包到相同路径（建议使用 `mvn clean package`）。运行时继续从 JAR 内读取技能，不依赖启动目录，也不要求部署时携带根目录技能文件。溯源、测试与旧脚本不作为技能运行资源打包。

其余运行时资源仍维护在 `src/main/resources/`。

当前启用9个技能、70个业务步骤。查看旧任务时，工作台事件和合并报告页面按当前启用节点展示；历史原始报告文件和完整审计记录保留，不会因技能调整被改写。

### 真实业务数据接口

已支持保留现有技能工具、通过统一 HTTP 客户端与独立业务适配方法接入内网数据。默认仍为 Mock。
当前配置统一维护在 `config/data-provider.internal.json`，默认 `DATA_PROVIDER_MODE=mock`，本版依据六份Excel的第二工作表补齐50项入参和382项唯一出参定义；主引擎继续使用七个接口。发票返回的购销金额可补充资金流请求，字段类型与已知默认值按文档适配；外层HTTP协议与鉴权仍须联调确认。字段中文说明和接口入参见配置的 `request_field_notes`、`field_descriptions`；POST 调查请求的供应商参数使用 `interface_params`，见 `config/investigation-request.example.json`。只支持扁平的 `interface_params`。本地 Mock 使用 `mock_request_defaults` 和模拟文件。Real 独立读取每个接口的 `request_constants`，仅在网关将 `response` 返回为字符串时二次解析。财报使用 `FINANCIAL_GATEWAY_URL`，其余六个接口使用 `INTERFACE_GATEWAY_URL`。同任务共享相同接口和请求参数的响应。
确认真实契约、更新对应映射并补齐地址/鉴权后，才可切换 `DATA_PROVIDER_MODE=real` 并重启服务。详见 [真实接口配置接入](docs/真实接口配置接入.md)。


必要工具的执行策略和各技能默认配置见 [按步骤取数改造说明](docs/按步骤取数改造说明.md)。必要工具成功后将结果交给模型；失败则传递 required_tool_failures 供如实说明，企业身份不匹配和取消仍中止。其余允许工具不自动查询，最终任务异常规则不变。


## 企业风险预警技能接入

新增 enterprise_warning（enterprise-risk-warning），包含企业识别、多维采集、事件编码、等级评估、关联传导、趋势研判六个阶段。当前共九技能、70个业务阶段/步骤。它等待 related_party、risk_extraction、verification、risk_evidence 完成后执行；间接等待行业、尽调、股权、财务分支完成。

该技能 allowed_tools 与 required_tools 均包含七个接口工具：工商、图谱、财报、发票、资金流、行内关联标志、涉诉。程序保证实际尝试所有接口，已成功查询的同参数据复用调查缓存；失败记录交给模型说明缺口，不能视为无风险。原始字段及中文含义沿用 config/data-provider.internal.json。

工作台增加第九个节点、六阶段详情与审计，合并HTML与单项/合并PDF通过统一节点注册表自动包含新技能。新模板见 enterprise-risk-warning/references/templates.md 的“模板1：风险预警报告（详细版）”，实际来源覆盖见 enterprise-risk-warning/references/data-sources.md。重警/中警/触警仅适用于有证据的事件，证据不足标待核实，不默认低风险。原七接口没有独立舆情、税务和官网检索能力，也不支持自动穿透查询其他企业，不声称已完成这些外部查询。

旧调查缺少新增技能时显示未执行说明，不重写原始报告或自动补跑。新调查才执行九技能全流程。验证执行 bash build.sh、bash test-progress.sh。


## 步骤结果与失败收尾修正（2026-12-14）

步骤分析使用 Skills.stepSystem() 与单独的步骤请求，不再传入完整客户报告模板或要求输出整篇Markdown的写作提示。报告模板仅在最终 writer 会话使用；分析规则参考资料仍在步骤会话中提供，必需工具准备、九技能依赖顺序不变。

步骤JSON支持 missing_sources 字符串数组，与 evidence_refs 分开。明确说明“未调用/未取得”的 insufficient_data 引用及 not_executed 缺口可移入 unavailable_refs，不作成功证据；若摘要仍声称已经取得该未查询来源则拒绝并反馈具体矛盾。仍不能凭文字声称工具已执行。工作台分别展示实际证据与缺失来源。

任一节点最终失败仍取消其他节点，不切换为分支容错。程序先发布本地 agent cancelled 生命周期，再等待工作线程最多5秒；SDK任务板清理单独以守护线程执行、最多等待5秒，异常/超时保留原始失败原因并记录cleanup限制，不再无限等待。底层供应商请求的取消是尽力而为，不能保证远端立即停止；不等待其退出而永久占用调查执行器。Main先写入内存终态及完成时间，再发送job结束事件，最终保存job.json，避免前端收到结束事件却读到running状态。此改动对重启后的新调查生效，不篡改旧调查记录。

FailureFinalizationTest 覆盖SDK清理永不返回的场景、其他节点取消、原始异常保留与任务failed终态；StepEvidenceFeedbackTest 覆盖明确缺失引用、摘要矛盾和分析提示不含客户模板。通过本机替身验证不等于远程模型每次都能遵循协议。
