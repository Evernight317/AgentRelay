# 测试记录

本文件只记录实际执行过的验证，不把测试计划写成已通过结果。

## 环境

- Windows 11
- Java 21 / Maven 3.9
- Python 3.12
- 本地默认数据库：H2（MySQL 兼容模式）
- 容器集成环境：MySQL 8 + RabbitMQ 3，由 `deploy/` 定义

## 验证记录

### 2026-12-06：初始化提交

- `mvn -DskipTests package`：通过，生成 Spring Boot 可执行 JAR。
- `mvn -q test`：通过，1 个 Spring Boot 上下文测试。
- 已在 H2 MySQL 兼容模式实际执行 Flyway V1，创建任务、节点、事件、Outbox 和工具调用表。
- 本阶段尚未实现业务接口，以上结果不代表可靠性测试已通过。

### 2026-12-06：Python Worker 阶段

- 在 `worker/.venv` 安装 editable 包及测试依赖。
- 执行 `python -m pytest --basetemp=.pytest-tmp-review`：**42 passed in 14.40s**。
- 覆盖 claim 204、API 字段、独立心跳、旧租约 409 停止、Checkpoint 恢复、失败一次后重试、审批、OpenAI 兼容客户端、AST 计算器、路径穿越与文件幂等。
- 本阶段使用 pytest/respx/mock，尚未据此宣称真实 MySQL/RabbitMQ 或进程崩溃恢复已经通过。

### 2026-12-06：RabbitMQ 唤醒与 OpenTelemetry

- 安装 `.[test,telemetry,rabbit]` 后独立执行完整 Worker 测试：**53 passed in 16.81s**。
- 新增 9 个 RabbitMQ 测试：无 URL 禁用、ack→wake、重复消息不直接执行、可唤醒轮询、周期兜底、重连退避、密码不进入日志及 main 生命周期。
- 在 D 盘运行 `otelcol-contrib 0.120.1`，通过真实 OTLP/HTTP 发送 Worker Span；Collector 日志确认收到 `agentrelay.otlp.smoke`，包含 `agentrelay.task_id` 和 `agentrelay.worker_id`。
- 该 OTLP 测试只证明导出链路；尚未宣称 Jaeger UI、控制面 Trace 或完整跨进程父子 Trace 已验证。

### 2026-12-06：真实 MySQL/RabbitMQ 端到端与故障注入

- 控制面回归：上下文 1 + API/可靠性 18 + Outbox 2，共 **21 tests，0 failures/errors/skipped**；新增断言保证 Outbox 只装 `NODE_READY` 唤醒提示。
- Worker 回归：**53 passed in 15.29s**。
- 使用原生 MySQL 8.4.0（127.0.0.1:13306）、RabbitMQ 3.13.7（5673）、Python Worker 和真实 Flyway migration 启动，readiness 为 UP。
- `basic / retry / approval / dag` 四组均 SUCCEEDED；事件数分别为 9 / 12 / 13 / 27，均从 1 连续递增；retry 与 approval 节点均为 2 attempts，DAG 四节点全部成功。
- 修复 Windows venv 启动器只杀父进程的问题，故障脚本改为对**自己拥有的精确 PID 进程树**执行强制终止，并保留日志。重新进行 3 次崩溃恢复，全部 `attempts=2`、SUCCEEDED、39 个连续事件；kill-to-success 为 **9.531 / 10.078 / 10.141 秒**。
- 上述时间包含 30 步 demo 剩余执行、2 秒租约和重试退避，不是纯 Reaper 延迟或 SLA。首次遗留 Worker 导致的 `attempts=1` 结果未计为通过。
- Prometheus 实际暴露 claim/recovery/outbox 计数。原生 `otelcol-contrib 0.120.1` 收到 Java `agentrelay-control-plane` 与 Python `agentrelay-worker` Span，Worker 的 HTTP Span 与 `agentrelay.node.run_once` 具有相同 Trace ID。
- Locust 2.48.0，10 用户、30 秒：POST 616、GET task 614、health 219，共 **1449 请求，0 失败**，聚合约 49.35 req/s；聚合 P95 28ms、P99 50ms。616 个负载任务随后全部排空：**616 SUCCEEDED / 0 FAILED**。这是单 Worker、demo 执行器的本机结果，不是容量规划。
- Docker Desktop 因当前 Windows 未启用 `VirtualMachinePlatform` 且会话无管理员权限而未能启动；**没有宣称容器运行测试通过**。Compose v2.32.4 配置合并校验和全部部署 YAML 解析已通过。

### 2026-12-06：GitHub Actions 真实服务容器

- [Run 47546255536](https://github.com/Evernight317/AgentRelay/actions/runs/47546255536) 已完成且 overall conclusion 为 **success**。
- `control-plane`、`worker`、`real-middleware-e2e` 三个 Job 全部 success。
- E2E Job 使用 GitHub 托管 Linux、MySQL 8.4 与 RabbitMQ 3.13 服务容器，执行 basic/retry/approval/DAG，并在停止主 Worker 后运行一次真实崩溃恢复。

## 后续必测矩阵

- 相同租户、相同幂等键并发创建只产生一个任务。
- 不同租户可以使用相同幂等键且互相隔离。
- 多 Worker 竞争同一节点只有一个获得租约。
- 旧 fencing token 不能续租、Checkpoint、完成或失败提交。
- 租约到期后任务可恢复，恢复后旧 Worker 提交被拒绝。
- 依赖未成功的节点不可领取。
- 可重试失败进入延迟重试，超过上限后任务失败。
- 审批前节点不可领取，审批后从 Checkpoint 继续。
- 工具逻辑调用重复时返回已有结果，参数变化时发生冲突。
- SSE 从指定事件序号重放，不重复、不丢事件。
- Outbox 发布失败后保留记录并可再次发布。
