# AgentRelay Python Worker

面向 Python 3.11+ 的同步轮询 Worker。它实现 `docs/internal-api.md` 中的内部 HTTP 契约：原子领取、`X-Worker-Token`、fencing token、心跳、Checkpoint、完成/失败和工具 prepare/complete。

## 安装与真实运行

先按仓库文档启动控制面，再在 **Windows PowerShell** 中执行：

```powershell
cd D:\tool\work\AgentRelay\worker
py -3.11 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -e ".[test,telemetry,rabbit]"

$env:CONTROL_PLANE_URL = "http://127.0.0.1:8080"
$env:WORKER_TOKEN = "控制面配置的内部 Worker 令牌"
$env:WORKER_ID = "worker-01"
$env:SUPPORTED_TYPES = "demo"
.\.venv\Scripts\python.exe -m agentrelay_worker.main
```

也可运行安装出的 `agentrelay-worker` 命令。Linux/macOS 使用 `python3.11 -m venv .venv` 和 `.venv/bin/python`。进程输出 JSON Lines 日志；`SIGINT`/`SIGTERM` 会唤醒当前执行并停止轮询。可用 `LOG_LEVEL=DEBUG` 调整日志级别。

### 环境变量

| 变量 | 默认值 | 含义 |
| --- | --- | --- |
| `CONTROL_PLANE_URL` | 必填 | 控制面 HTTP(S) 根地址 |
| `WORKER_TOKEN` | 必填 | 放在每个内部请求的 `X-Worker-Token` 中 |
| `WORKER_ID` | 主机名 | 租约所属 Worker ID |
| `SUPPORTED_TYPES` | `demo` | 逗号分隔的节点类型 |
| `POLL_INTERVAL` | `1.0` | 空领取后的等待秒数 |
| `LEASE_SECONDS` | `30` | 领取及续租请求中的租约秒数 |
| `HEARTBEAT_INTERVAL` | `10.0` | 独立心跳线程的间隔，必须小于租约秒数 |
| `DEMO_STEP_DELAY` | `0.2` | demo 每步的协作式等待秒数，可设为 `0` |
| `WORKER_WORK_DIR` | `agentrelay-work` | 使用文件工具时允许访问的工作目录 |
| `RABBITMQ_URL` | 未设置 | 可选 AMQP 连接 URL；只有设置后才启动唤醒消费者 |
| `RABBITMQ_QUEUE` | `agentrelay.node.ready` | 控制面 Outbox 发布 `node.ready` 的目标队列 |

### 可选 OpenTelemetry

```powershell
.\.venv\Scripts\python.exe -m pip install -e ".[test,telemetry]"
$env:OTEL_EXPORTER_OTLP_ENDPOINT = "http://127.0.0.1:4318"
$env:OTEL_EXPORTER_OTLP_PROTOCOL = "http/protobuf"
```

启用后会为每次 `run_once` 创建执行 Span、记录 task/node/worker/fencing token 属性，自动插桩 httpx，并在 JSON 日志中加入 `traceId`/`spanId`。未设置 OTLP endpoint 时不启用导出；设置 endpoint 但未安装 `telemetry` extra 会明确报配置错误。

### 可选 RabbitMQ 唤醒

```powershell
.\.venv\Scripts\python.exe -m pip install -e ".[test,telemetry,rabbit]"
$env:RABBITMQ_URL = "amqp://guest:guest@127.0.0.1:5673/%2f"
$env:RABBITMQ_QUEUE = "agentrelay.node.ready"
```

仅设置 `RABBITMQ_URL` 后才启动独立后台消费者；未设置时不导入 pika，Worker 只使用周期轮询。队列需与控制面 `rabbit` profile 的 durable queue/binding 配置一致。连接或消费异常会在后台按 0.5～5 秒指数退避重连，日志不会输出连接 URL 或其中的密码。

消费者收到控制面 Outbox 的 `node.ready` 后只执行 `basic_ack`，然后唤醒一次轮询/claim；**不会根据消息体直接执行节点**。即使 ack 后、唤醒前进程崩溃，周期轮询仍会兜底。RabbitMQ 发布和消费都是至少一次语义，重复消息可能合并为一次唤醒，也可能造成额外的空 claim，均为正常情况。数据库中的原子 claim、fencing token 和状态检查负责逻辑去重，RabbitMQ 消息不是任务事实数据源。

## 执行器

### demo

demo 是确定性执行器，默认执行 `prepare → process → respond` 三步，**不是 LLM**。节点 `payload` 是 JSON 字符串，例如：

```json
{"input":"hello","steps":3,"await_approval":false,"fail_once":false}
```

`steps` 可设为 3～1000，用于延长故障注入的执行窗口；额外步骤是确定性的空迭代，不代表额外模型调用。也支持以 `text` 或 `message` 提供输入。

每一步后都保存 Checkpoint。Checkpoint 是执行器自有 JSON，包含 `version`、`nextStep`、`steps`、`failedOnce` 和 `approvalRequested`：

- 新领取带有该 Checkpoint 时，从 `nextStep` 继续，不重复已经完成的步骤。
- `await_approval=true` 在第一步后再次保存 Checkpoint，并以 `awaitingApproval=true` 释放租约。审批后重新领取，从第二步继续。
- `fail_once=true` 在第二步后先把 `failedOnce=true` 持久化，再报告可重试失败。第二次执行依赖这个 Checkpoint 跳到第三步并成功，不依赖进程内计数器。
- 最终结果是由 complete API 提交的 JSON 字符串，包含答案、各步数据和本次起始步骤。

### openai（可选，不需要 openai 包）

只有同时设置下面三个变量，且将 `openai` 放入 `SUPPORTED_TYPES` 时才注册 OpenAI 兼容执行器：

```powershell
$env:SUPPORTED_TYPES = "demo,openai"
$env:OPENAI_API_KEY = "真实服务密钥"
$env:OPENAI_BASE_URL = "http://127.0.0.1:9000/v1"
$env:OPENAI_MODEL = "真实模型名"
```

它使用 httpx 请求 `POST {OPENAI_BASE_URL}/chat/completions`。payload 可提供 `messages` 数组，或提供 `input`/`text` 以及可选 `system`。未配置时不会注册 openai，也不会伪造模型响应。`openai` 可选依赖并非必须，当前实现仅使用 httpx。

### 自定义 SPI

继承 `agentrelay_worker.executors.base.Executor`，实现 `node_type` 和 `execute(claim, context)`，返回 JSON 字符串，并在 `ExecutorRegistry` 注册。执行器应调用：

- `context.checkpoint(json_string)` 保存可恢复状态；
- `context.request_approval(json_string)` 请求审批并释放租约；
- `context.check_active()` 和 `context.sleep(seconds)` 响应取消。

心跳、Checkpoint 或工具请求的 HTTP 409 会标记租约丢失并唤醒协作式等待；Worker 随后不会提交 complete/fail。自定义执行器必须配合检查取消状态。已经开始的第三方 HTTP 请求或外部副作用无法被 Python 强制撤销，返回后会再次检查租约且不会提交节点结果。

## demo 工具客户端

`agentrelay_worker.tools.ToolClient` 提供：

- `calculate`：手工遍历 AST，仅支持数字及 `+ - * / // % **` 和一元正负号，不调用 `eval`；拒绝函数、属性、导入、容器及过大表达式。
- `file.read`：读取工作目录内 UTF-8 文件。
- `file.write`：使用稳定的逻辑 `call_key`、规范化参数的 SHA256 请求哈希、同目录临时文件和 `os.replace` 原子替换。

`file.write` 默认 call key 由目标路径派生，因此同一节点对同一路径的重试会复用 key；同一 key 更改内容会生成不同请求哈希，应由控制面以 409 拒绝。一个节点需要多次逻辑写入同一路径时，调用方必须显式传不同的稳定 `call_key="..."`。

每次调用都先执行 tool prepare；若控制面返回 `shouldExecute=false`，直接返回已存结果，不重复写文件。文件操作前也会校验 fencing token 对应的上下文是否仍有效。

**路径限制不是针对恶意代码的安全沙箱。** 它会拒绝绝对路径、`..` 穿越和逃逸工作目录的符号链接，但不用于隔离不可信 Python 代码，也无法消除所有操作系统竞态。文件写入原子替换不等于事务回滚。

## 测试

```powershell
cd D:\tool\work\AgentRelay\worker
.\.venv\Scripts\python.exe -m pytest
```

测试使用 pytest、respx 和 mock，不依赖真实控制面、RabbitMQ 或 LLM，覆盖 204、请求字段、旧租约 409 停止、Checkpoint 恢复、`fail_once`、审批等待、AST 拒绝、路径穿越、文件写入哈希和幂等重放，以及 Rabbit ack+wake、重复消息、退避重连和无 URL 禁用。

## 可靠性边界

- 控制面仍是租约和状态迁移的唯一事实来源；Worker 不用本地时钟判断租约是否合法。
- 不使用 Celery，也没有 Celery 自动重试。可重试失败由 fail API 明确上报，恢复由控制面决定。
- 语义是至少一次执行，**不声称 exactly-once**。崩溃可能发生在副作用之后、结果上报之前。
- RabbitMQ 唤醒同样至少一次且可重复；Worker 不信任消息体，只有控制面原子 claim 能启动节点执行，周期轮询在消息丢失或连接故障时兜底。
- 工具幂等只减少重复副作用；非幂等外部系统必须接受业务幂等键，结果未知时需要人工处理。
- 心跳的普通网络错误会记录并在下个间隔重试；409/租约冲突会停止协作式执行。complete 请求结果未知时不会再调用 fail 制造第二次状态提交。
