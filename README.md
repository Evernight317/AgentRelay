# AgentRelay

[![CI](https://github.com/Evernight317/AgentRelay/actions/workflows/ci.yml/badge.svg)](https://github.com/Evernight317/AgentRelay/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Python 3.11+](https://img.shields.io/badge/Python-3.11%2B-blue)

> Durable, recoverable execution for long-running AI Agent tasks.

AgentRelay 将 **Agent 执行逻辑**与**分布式执行可靠性**分离。它不是另一个聊天 Demo，而是一个可运行、可做故障注入的执行平台：Spring Boot 控制面负责状态、租约与审计，Python Worker 负责节点执行；MySQL 是事实来源，RabbitMQ 只传递可重复的唤醒提示。

## 为什么值得看

长时 Agent 的难点通常发生在模型回答之外：Worker 宕机后谁接管、旧 Worker 晚到写入如何拒绝、消息重复如何避免重复执行、工具调用如何对账、审批期间其他 DAG 分支如何继续、SSE 断开后如何补事件。AgentRelay 用可测试的数据库协议处理这些问题。

### 已实现

- **持久化 DAG**：fan-out/fan-in、环检测、依赖解锁、节点级最大重试次数。
- **幂等创建**：API Key 服务端映射租户，`Idempotency-Key` + 规范化请求 SHA-256；并发由唯一约束兜底。
- **互斥执行**：固定 Task→Node 悲观锁顺序、原子 claim、数据库时钟租约、单调 fencing token。
- **可恢复 Worker**：独立心跳、执行器自有 Checkpoint、过期接管、有限重试与指数退避。
- **Transactional Outbox**：状态与 `NODE_READY` 同事务落库；稳定 message ID、publisher confirm、失败保留；Rabbit 唤醒 + 周期轮询兜底。
- **工具对账**：逻辑 call key、请求哈希冲突检测、幂等结果复用、非幂等未知结果不盲目重放。
- **节点级人工审批与取消**：不使用会阻塞无关分支的全局 Task 等待状态。
- **持久事件与 SSE**：任务内连续序号、分页、`Last-Event-ID` 重放，不混用易丢的内存 Pub/Sub。
- **可观测性**：Prometheus/Micrometer、JSON 日志、Java 与 Python OpenTelemetry OTLP Span。
- **执行器 SPI**：确定性 demo；可选真实 OpenAI-compatible HTTP 执行器，不配置密钥时不会伪造模型回答。

## 架构

```mermaid
flowchart LR
    C[API Client] -->|REST / SSE| CP[Spring Boot Control Plane]
    W[Python Worker] -->|claim / heartbeat / checkpoint / complete| CP
    CP -->|Task → Node lock + DB clock| DB[(MySQL / H2)]
    CP -->|same transaction: state + event + outbox| DB
    CP -->|confirmed NODE_READY hint| MQ[(RabbitMQ)]
    MQ -->|ack + wake only| W
    W -->|periodic claim fallback| CP
    CP --> PROM[Prometheus]
    CP --> OTEL[OTLP Collector]
    W --> OTEL
    OTEL --> JAEGER[Jaeger / debug exporter]
```

**关键不变量**：数据库状态与事件序号是事实；消息不是执行凭证。每个 Worker 操作都必须同时匹配 node、worker ID、当前 fencing token 和有效租约，旧 Worker 的迟到提交返回 409。

## 快速开始

### Docker Compose

```bash
docker compose up --build
```

启动 MySQL、RabbitMQ、控制面和一个 demo Worker。默认端口：API `8080`，RabbitMQ Management `15673`。默认凭据只用于本地开发，部署前必须更换。

包含 Prometheus、OTel Collector、Jaeger 和 Grafana：

```bash
docker compose -f docker-compose.yml -f deploy/compose.observability.yml \
  --profile observability up --build
```

访问 Grafana `http://localhost:3000`（匿名只读 Viewer）或 Jaeger `http://localhost:16686`。不要把该开发配置直接暴露到公网。

### 无 Docker：H2 + 本地 Worker

要求 Java 21、Maven 3.9+、Python 3.11+。

```bash
# 终端 1：默认使用持久化 H2 文件，RabbitMQ 可选
cd control-plane
mvn spring-boot:run
```

```bash
# 终端 2
cd worker
python -m venv .venv
# Windows PowerShell: .\.venv\Scripts\Activate.ps1
# Linux/macOS: source .venv/bin/activate
python -m pip install -e .
export CONTROL_PLANE_URL=http://127.0.0.1:8080
export WORKER_TOKEN=dev-worker-token
export WORKER_ID=worker-01
export SUPPORTED_TYPES=demo
# Windows PowerShell 使用 $env:NAME = "value"
python -m agentrelay_worker.main
```

创建并查询一个任务：

```bash
curl -X POST http://127.0.0.1:8080/api/v1/tasks \
  -H 'X-API-Key: dev-api-key' -H 'Idempotency-Key: hello-001' \
  -H 'Content-Type: application/json' \
  -d '{"goal":"hello AgentRelay"}'

curl http://127.0.0.1:8080/api/v1/tasks/<task-id> -H 'X-API-Key: dev-api-key'
curl -N 'http://127.0.0.1:8080/api/v1/tasks/<task-id>/stream?after=0' \
  -H 'X-API-Key: dev-api-key'
```

也可以运行完整脚本：`python scripts/e2e_demo.py --scenario dag`（`basic / retry / approval / dag`）。

## 已执行的验证

所有结果及限制见 [测试记录](docs/testing.md)，不是待实现清单。

| 验证 | 实际结果 |
| --- | --- |
| GitHub Actions | [Run 47546255536](https://github.com/Evernight317/AgentRelay/actions/runs/47546255536)：Java、Python、真实中间件 E2E 三 Job 全通过 |
| Java 控制面 | 21 tests，0 failure/error/skipped；`mvn package` 成功 |
| Python Worker | 53 tests passed；含心跳、409、恢复、工具、Rabbit 与 telemetry |
| 真实 MySQL 8.4 + RabbitMQ 3.13 | Flyway/readiness 成功；basic、retry、approval、四节点 DAG 全成功 |
| Worker 强制终止恢复 | 3/3 成功，均为第 2 次 attempt，事件序号连续；9.531 / 10.078 / 10.141 秒 kill-to-success |
| OTLP | 原生 Collector 实际收到 Java 与 Python Span；Worker HTTP 与执行 Span 共用 Trace ID |
| Locust 本机冒烟 | 10 用户、30 秒、1449 请求、0 失败，聚合约 49.35 req/s；616 个任务最终全部成功 |

故障时间包含 demo 剩余步骤、租约和退避，**不是生产 SLA**。Locust 测量的是本机 API 路径，**不是模型推理吞吐或容量承诺**。当前 Windows 会话无法启用 Docker Desktop 所需功能，因此原生中间件测试是真实执行的，Compose 仅完成配置解析；GitHub Actions 已在 Linux 的 MySQL/RabbitMQ 服务容器上通过四组场景及一次崩溃恢复。

## 明确的可靠性边界

- **至少一次，不是端到端 exactly-once。** 副作用成功后、结果上报前仍可能崩溃。
- fencing 保护的是 AgentRelay 控制面数据库写入；外部资源必须支持业务幂等键或资源侧 fencing。
- 非幂等工具的结果未知时进入 `UNKNOWN`，需要外部对账，不能自动假设失败并重试。
- Checkpoint 由执行器定义；不会宣称能从任意 LLM Token 流中间无损续传。
- demo 工具的路径限制不是恶意代码安全沙箱。不可信代码需要容器/微 VM、资源限制和独立威胁模型。
- 当前为固定 DAG、单进程 Worker 执行节点；生产化仍需分库扩缩容、保留清理、密钥管理、TLS、限流和更完整的资源隔离。

## 文档导航

- [架构与不变量](docs/architecture.md)
- [公开 API](docs/public-api.md) · [Worker 内部协议](docs/internal-api.md)
- [故障模型](docs/failure-model.md) · [协议示例](docs/protocols.md)
- [运行、原生中间件与观测](docs/operations.md)
- [测试、故障与实测结果](docs/testing.md)
- [Worker 配置与执行器 SPI](worker/README.md)
- [负载实验](loadtest/README.md)
- [简历与面试使用说明](docs/resume-guide.md)
- [贡献指南](CONTRIBUTING.md) · [安全说明](SECURITY.md)

## 技术栈

Java 21 · Spring Boot 3.5 · Spring MVC/Data JPA/AMQP · Flyway · MySQL 8.4 · H2 · RabbitMQ 3.13 · Python 3.11+ · httpx · pika · pytest/respx · Micrometer/Prometheus · OpenTelemetry · Locust · GitHub Actions

## License

[MIT](LICENSE)
