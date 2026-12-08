# 企业尽调分析工作台（Java 17 / AgentScope）

本项目通过九个技能开展企业尽调分析，支持网页操作、实时步骤与审计展示，以及 Markdown 和合并 HTML 报告输出。当前实现为 Java，构建与运行不需要 Python。

当前使用 AgentScope Java **2.0.4**。官方 `ReActAgent` 承担模型推理和工具调用，官方 `LocalTeamClient` 管理团队任务板、依赖与任务状态；项目自己的 `AgentTeamPipeline` 负责固定九技能流程的创建、执行驱动、线程池和结果交接。当前没有直接使用一个名为 `TeamPipeline` 的 Java 官方类。

## 当前能力与边界

- 支持 Java 17；构建脚本、Maven 配置和测试脚本均以 Java 17 为目标。
- 内网存在兼容模型接口时，可以执行完整智能体调查，无需访问公网。
- 没有模型接口时，可以使用离线预览验证九技能依赖、模拟数据和报告输出。
- 当前业务数据来自打包的 `mock/*.json`，未接入真实行业、政策、财务或征信数据库。输入真实企业名称不会自动查询该企业的真实资料。
- 用户材料目前仅支持不超过 10000 字的文本。尚未实现 PDF、Word、Excel、图片上传与解析；把文件放进目录不会自动读取。
- 当前网页服务只监听 `127.0.0.1`，仅本机可访问；没有 `--host` 参数。供其他内网电脑访问前，需要修改监听配置或配置可访问本机服务的反向代理。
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

网页按“调查录入 → 流水线执行 → 红线复核 → 报告产出”分四个阶段展示。流水线成功后停留在执行页，点击“下一步：红线复核”查看 D1–D7，再点击“下一步：报告产出”查看报告；支持返回上一步。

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

`history` 可省略，最多6条 `user` / `assistant` 消息。问题最多2000字；回答返回 `answer`、安全渲染的 `answer_html`、`citations`、`answer_mode`、`notice` 和本次范围快照。接口沿用现有服务的调查访问边界，服务重启后任务仍按原有机制处理。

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
| `policy` | 信贷政策环境分析 | 无 | 6 |
| `risk_evidence` | 风险逆向思维链 | 无 | 6 |
| `verification` | 反欺诈多模态交叉验证 | 无 | 7 |
| `due_diligence` | 尽调主引擎 | 行业分析 | 10 |
| `equity` | 股权穿透及关联方分析 | 尽调主引擎 | 10 |
| `financial` | 财务报表深度分析 | 股权穿透及关联方分析 | 10 |
| `related_party` | 关联交易识别与风险排查 | 财务报表深度分析 | 4 |
| `risk_extraction` | 信贷风险结构化提取 | 财务报表深度分析 | 7 |

共 70 个业务步骤。前四个节点并行启动；行业报告通过后即可启动尽调，不等待与其无依赖的节点。

### 工具注册与取数门禁

`Toolkit.registerAgentTool()` 注册的是当前技能可以调用的工具，不是在注册九个技能本身。当前必需工具为：

| 技能范围 | 前置工具执行顺序 |
| --- | --- |
| 财务分析 | `query_financial_data` → `calculate_financial_indicators` → `get_data_quality_summary` |
| 关联交易分析 | `get_customer_basic_info` → `get_equity_penetration` → `get_related_party_list` → `get_transaction_flows` → `get_data_source_status` |
| 其他七个技能 | `query_skill_data` |

程序在业务步骤开始前通过 `prepareData()` 实际执行这些工具，把结果交给 Agent，并记录成功状态。接口异常、返回 `no_data` 等失败状态，或缺少必需工具成功记录时，不允许继续分析和生成报告。模型文本声称“已查询”不能代替真实执行记录。

Agent 在分析期间仍可追加调用已注册工具。前置取数与 Agent 发起的调用共用 `executeTool()` 和实际业务实现，审计中分别记录为 `preflight` 与 `agent_tool`。

工具执行成功表示取得本项目接口的返回结果；数据源仍可能包含模拟数据、缺失材料或不可用来源，这些限制需要保留在分析和报告中。

### 步骤结果与报告交付

- 各步骤返回结构化状态、业务摘要和证据引用，支持完成、资料不足、不适用三种结果。
- 步骤格式不符合契约时最多修正一次；仍不符合则该技能失败。
- 最终报告使用独立 Agent 会话，接收步骤结果及数据快照。财务快照限制为目标年度及以前最近三个可用年度。
- 报告先生成一次，交付校验失败最多再修正两次；修正不重新执行已完成的业务步骤。
- 报告通过交付校验后才完成团队任务并解锁下游。交付成功不表示企业无风险或缺失资料已经核验。
- 技能最终失败会使完整调查失败，并取消其余未完成任务。
- 最终合并 HTML 是九份报告的页面组织，不额外调用一个综合分析 Agent。

## 输出与排查

```text
runs/<调查ID>/
├── audit.jsonl                 # 实际事件、工具执行、步骤状态和报告校验审计
├── summary.json                # 调查完成或失败摘要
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
| 报告经两次修正仍失败 | 对照 `*.validation.json` 和 `*.raw.md`，检查真实缺失项与模板格式 |
| 年度不存在 | 使用当前模拟数据中的 2022—2025，或修改数据提供层接入实际年度 |
| 其他电脑无法访问网页 | 当前只监听 `127.0.0.1`，修改端口不会自动开放内网监听 |
| 修改代码或 CSS 后没有变化 | 重新 `./build.sh`，重启 Java 服务并刷新页面 |

任务执行状态和团队存储当前在内存中，服务重启不会自动恢复或继续旧调查。历史输出文件会保留，可直接打开已保存的 HTML 报告。已生成的 HTML 内嵌样式，更换 JAR 不会自动重渲染历史文件。

## 内网离线部署

已构建后，最小运行文件为：

```text
部署目录/
├── run.sh
├── .env                       # 完整智能体调查需要；离线预览可不配置
├── lib/                       # 保留全部随项目提供的 JAR
├── target/
│   └── credit-analysis.jar
└── runs/                      # 自动创建，运行用户需要写权限
```

网页、CSS、技能文档、报告模板和模拟 JSON 均已打包到 JAR，不依赖公网 CDN。部署运行不需要 Python、Node.js 或 Maven，也不需要复制临时测试用的 JDK 下载目录。内网机器自行安装 JDK 17 即可。

若要在目标机器重新编译，还需带上源码、`build.sh` 和 `src/main/resources/`。本项目的脚本面向 Bash；Windows 可使用相应 Shell，或直接通过 Java 启动（类路径分隔符为 `;`）：

```powershell
java --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED -Dfile.encoding=UTF-8 -cp "target/credit-analysis.jar;lib/*" com.credit.Main --env-file .env
```

## 开发与测试

```bash
chmod +x test-progress.sh
./test-progress.sh
```

脚本使用 Java 17 编译目标，运行只读问答与引用隔离检查、数据门禁与步骤契约检查、财务报告保留验证、九技能 SDK 本机模型替身测试，以及前端渲染和事件顺序测试。需要 Node.js 运行前端测试，并允许测试进程监听本机临时端口；不需要真实模型密钥。

2026-12-07 已使用真实 **Temurin JDK 17.0.21.1（macOS ARM64）** 完成编译、回归测试，以及网页启动、九技能离线调查、报告下载、审计与 SSE 接口验证。AgentScope 模型协议通过本机替身验证，尚未与用户内网模型做实际联调。

开发入口：

| 文件 | 职责 |
| --- | --- |
| `src/main/java/com/credit/Main.java` | 网页服务、调查提交、CLI、报告和事件接口 |
| `src/main/java/com/credit/Support.java` | 九技能节点与依赖、请求校验、公共方法 |
| `src/main/java/com/credit/Analysis.java` | 调查入口、最终归档与合并报告 |
| `src/main/java/com/credit/AgentTeamPipeline.java` | 官方任务板适配、任务执行驱动与结果交接 |
| `src/main/java/com/credit/Agents.java` | 当前技能的提示词、分析与报告 Agent、交付校验 |
| `src/main/java/com/credit/AgentScopeAgent.java` | 官方 ReActAgent、工具注册、前置取数和审计包装 |
| `src/main/java/com/credit/SkillExecution.java` | 70 步解析与执行、结构化结果、写作资料快照 |
| `src/main/java/com/credit/Toolbox.java` | 工具 Schema、业务分派与数据准备门禁 |
| `src/main/java/com/credit/DataProvider.java` | 模拟数据读取和字段转换，真实业务数据接入点 |
| `src/main/java/com/credit/Indicators.java` | 财务指标的确定性计算 |
| `src/main/java/com/credit/InvestigationQa.java` | 当前调查资料检索、独立只读问答、原文引用核对 |
| `src/main/resources/qa.js` | 可拖动全局问答窗口与任务隔离对话 |
| `src/main/java/com/credit/RedlineReview.java` | 已有报告的 D1–D7 只读结果提取，缺失或冲突保持待核实 |
| `src/main/java/com/credit/Reports.java` | 报告整理、交付规则与 HTML 渲染 |
| `src/main/java/com/credit/AuditTrail.java` | 事件序列、审计落盘与 SSE 所需记录 |

运行时资源以 `src/main/resources/` 为准。仓库根目录的各技能目录及其溯源资料用于参考，修改这些目录不会自动替换 JAR 中的资源；修改运行时文档和模板后需重新构建。
