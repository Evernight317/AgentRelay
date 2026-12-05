# AgentRelay

> Durable, recoverable execution for long-running AI Agent tasks.

AgentRelay 是一个面向长时 Agent 任务的后端平台：**Spring Boot 控制面 + Python Worker + MySQL/H2 + RabbitMQ Outbox**。项目重点不是再实现一个聊天框架，而是处理 Worker 宕机、消息重复、租约竞争、工具幂等、人工审批和 SSE 断线恢复。

## 核心能力

- 任务级幂等创建与持久化 DAG
- 基于数据库租约和 fencing token 的 Worker 互斥执行
- Checkpoint、超时接管、有限重试与指数退避
- Outbox 可靠消息投递，RabbitMQ 至少一次语义
- 工具逻辑调用去重和参数哈希校验
- 人工审批、取消、审计事件及 SSE 断点重放
- 单元测试、故障注入和 Locust 压测脚本

## 仓库结构

```text
control-plane/       Spring Boot / Java 21 控制面
worker/              Python 3.11+ 可恢复 Worker
deploy/              MySQL、RabbitMQ 与完整栈编排
docs/                架构、可靠性、API 与测试文档
scripts/             本地运行和故障演示脚本
loadtest/            可复现压测场景
```

## 当前状态

仓库正在按可验证的小步提交构建。各阶段已经运行的测试记录在 `docs/testing.md`；未在当前机器运行的容器集成测试不会标记为已通过。

## 文档

- [架构与可靠性边界](docs/architecture.md)
- [Worker 内部 API](docs/internal-api.md)
- [测试与故障注入](docs/testing.md)

## License

MIT
