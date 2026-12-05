# 本地运行与部署

## 1. 最轻量本地模式

要求：Java 21、Maven 3.9、Python 3.11+。默认使用 H2 文件数据库，不需要 RabbitMQ；Worker 通过轮询获得可执行节点，Outbox 使用本地发布器。

```powershell
cd control-plane
mvn spring-boot:run
```

另一个终端：

```powershell
cd worker
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -e '.[test,telemetry,rabbit]'
$env:CONTROL_PLANE_URL='http://localhost:8080'
$env:WORKER_TOKEN='dev-worker-token'
$env:SUPPORTED_TYPES='demo'
.\.venv\Scripts\python.exe -m agentrelay_worker.main
```

开发默认值仅用于本机：`dev-api-key` 映射到 `local` 租户，Worker token 为 `dev-worker-token`。真实部署必须覆盖这些值并限制内部网络。

## 2. 运行确定性端到端场景

```powershell
python scripts/e2e_demo.py --scenario basic
python scripts/e2e_demo.py --scenario retry
python scripts/e2e_demo.py --scenario approval
python scripts/e2e_demo.py --scenario dag
```

这些场景使用 demo 执行器，不产生模型 API 费用，也不会把确定性输出描述为真实 LLM 结果。

## 3. D 盘原生 MySQL/RabbitMQ 集成环境

本次开发机未启用 Docker 所需的 Virtual Machine Platform，因此使用原生中间件做真实集成测试：

- MySQL：`127.0.0.1:13306`，数据库 `agentrelay`
- RabbitMQ：AMQP `127.0.0.1:5673`
- 本地开发账号：`agentrelay/agentrelay`；RabbitMQ 默认 `guest/guest` 仅限本地测试，请不要向局域网或公网暴露这些端口

```powershell
cd control-plane
$env:SPRING_PROFILES_ACTIVE='mysql,rabbit'
$env:MYSQL_HOST='127.0.0.1'
$env:MYSQL_PORT='13306'
$env:SPRING_RABBITMQ_HOST='127.0.0.1'
$env:SPRING_RABBITMQ_PORT='5673'
mvn spring-boot:run
```

启用 Rabbit profile 时，在 Worker 终端额外设置 `$env:RABBITMQ_URL='amqp://guest:guest@127.0.0.1:5673/%2f'` 和 `$env:RABBITMQ_QUEUE='agentrelay.node.ready'`，让唤醒消息被消费；未设置时 Worker 仍可轮询，但不会消费该队列。

这些端口是本次开发环境配置，不是应用的固定要求；标准 Compose 仍在容器网络中使用 3306/5672。

## 4. Docker Compose

在已启用 WSL2 或其他受支持后端的 Docker Desktop 环境：

```powershell
docker compose up --build
```

控制面位于 `http://localhost:8080`，RabbitMQ 管理界面位于 `http://localhost:15673`。

加入可观测组件：

```powershell
docker compose -f docker-compose.yml -f deploy/compose.observability.yml up --build
```

- Grafana：`http://localhost:3000`（匿名只读，仅用于本地）
- Prometheus：`http://localhost:9090`
- Jaeger：`http://localhost:16686`

不要在公网直接使用本仓库的匿名 Grafana、默认凭据或开放端口配置。

### 无 Docker 的原生 Collector 冒烟验证

本次开发机也可运行 D 盘版 Collector，直接在日志查看接收到的 Span：

```powershell
D:\tool\runtimes\otelcol\otelcol-contrib.exe --config deploy/otel-collector-local.yml
```

控制面设置 `MANAGEMENT_TRACING_SAMPLING_PROBABILITY=1.0` 和 `MANAGEMENT_OTLP_TRACING_ENDPOINT=http://127.0.0.1:4318/v1/traces`；Worker 设置 `OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:4318`、`OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf`。该配置只证明 OTLP 导出与 Span 属性，不提供长期 Trace 存储。

## 5. 负载实验

```powershell
D:\tool\runtimes\agentrelay-loadtest\Scripts\python.exe -m locust `
  -f loadtest/locustfile.py --host http://localhost:8080 `
  --users 20 --spawn-rate 5 --run-time 2m --headless `
  --csv loadtest/results/api
```

只在可丢弃的本地环境运行。报告必须附上硬件、数据库、Worker 数、模型/执行器类型、样本量和错误率；负载测试不能替代并发正确性测试。
