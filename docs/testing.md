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
