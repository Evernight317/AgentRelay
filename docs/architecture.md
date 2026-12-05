# AgentRelay 架构与可靠性边界

## 1. 目标

AgentRelay 面向可能运行数分钟到数小时的 Agent 任务，提供持久化状态、DAG 依赖、Worker 租约、故障接管、Checkpoint、工具幂等、人工审批、取消和 SSE 事件回放。

它不是一个新的 Agent 推理框架。Agent/ContractNet 属于执行器，AgentRelay 负责让执行过程可恢复、可审计。

## 2. 组件

- **Spring Boot 控制面**：唯一负责数据库状态迁移、认证、租约校验、事件分配和 Outbox 写入。
- **MySQL**：任务、节点、事件和工具调用的事实数据源。本地开发使用兼容模式 H2。
- **RabbitMQ（生产 profile）**：传递“节点可能已就绪”的唤醒消息，不作为事实数据源。消息丢失由恢复扫描和 Worker 轮询兜底。
- **Python Worker**：通过内部 HTTP API 领取、续租、Checkpoint 和提交结果；支持确定性演示执行器及可插拔 Agent 执行器。
- **SSE**：控制面周期性读取持久化事件并按 `(task_id, event_sequence)` 顺序推送，断线通过 `Last-Event-ID` 重放。

## 3. 核心不变量

1. 一个租户的一个幂等键只能创建一个逻辑任务。
2. 一个节点同一时刻只有一个有效租约；每次成功领取都会增加 fencing token。
3. 心跳、Checkpoint、完成和失败提交必须同时匹配节点、Worker、fencing token 与 `LEASED` 状态。
4. 状态迁移与业务事件、Outbox 记录在同一个数据库事务中提交。
5. RabbitMQ 使用至少一次语义；任何消息都可重复，Worker 不根据消息直接执行，而是向控制面原子领取。
6. 节点只有在所有依赖成功后才能被领取。
7. 工具调用以 `(node_id, call_key)` 标识逻辑调用；同一调用使用不同参数必须被拒绝。
8. 取消和租约恢复不能撤销已经产生的外部副作用，只能阻止旧 Worker 再提交状态。

## 4. 故障处理

### Worker 宕机

Worker 停止心跳后租约到期。恢复扫描锁定节点，将其重新置为可领取或按重试上限标记失败。新领取获得更大的 fencing token；旧 Worker 的迟到提交返回冲突。

### 控制面在“写库”和“发消息”之间宕机

Outbox 与状态同事务写入。Relay 反复发布未发布记录；如果发布成功但标记发布前宕机，消息会重复，这是有意接受的至少一次语义。

### 工具执行成功但完成上报前宕机

对于真正幂等的工具，Worker 可以使用相同 `call_key` 和请求哈希重新执行。非幂等工具必须由外部系统接受同一个业务幂等键；无法确认结果时进入人工处理，而不是盲目重放。

## 5. MVP 边界

- DAG 在创建任务时固定，不支持运行中任意改图。
- 节点级 Checkpoint 由执行器定义，控制面不解释其内容。
- 默认本地模式不需要 RabbitMQ，Worker 使用轮询；`rabbit` profile 启用 Outbox 发布。
- 演示执行器用于可重复故障测试，不声称本身是 LLM；OpenAI 兼容执行器只有配置真实服务时才调用模型。
- 内置文件工具只允许受限工作目录；它不是针对恶意代码的强安全沙箱。
- 首版不包含跨地域多活、分布式 Exactly Once、动态 DAG 编辑或 Kubernetes 自动扩缩容。

## 6. 状态

任务：`PENDING → RUNNING → SUCCEEDED / FAILED / CANCELLED`。审批是节点级控制状态，不暂停同一 DAG 中其他可运行的并行节点；API 可以聚合展示等待审批数量。

节点：`READY → LEASED → SUCCEEDED`；可重试失败或租约到期回到 `READY`，审批进入 `WAITING_APPROVAL`，审批后回到 `READY`，终态为 `SUCCEEDED / FAILED / CANCELLED`。

Worker 的本地时钟不参与租约合法性判断。租约计算和过期比较以控制面数据库时间为准，避免多控制面实例的时钟偏差。
