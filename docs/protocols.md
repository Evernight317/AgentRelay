# 关键协议时序

## Worker 领取与完成

```mermaid
sequenceDiagram
    participant W as Python Worker
    participant C as Control Plane
    participant D as MySQL
    participant Q as RabbitMQ

    C->>D: 状态变更 + Event + Outbox（同一事务）
    Note over C,Q: 事务提交后，Relay 才发布唤醒消息
    C-->>Q: node.ready / 稳定 message ID
    W->>C: claim(workerId, supportedTypes)
    C->>D: 读取数据库当前时间
    C->>D: 锁 Task → 锁 Node，重检状态/依赖/退避
    C->>D: fencingToken + 1，写 Worker 与租约
    C-->>W: nodeId + fencingToken + Checkpoint
    loop 执行期间
        W->>C: heartbeat(nodeId, workerId, token)
        C->>D: 条件校验并延长未过期租约
        W->>C: checkpoint(token, executorState)
        C->>D: 同 token 校验后保存
    end
    W->>C: complete(token, result)
    C->>D: 条件提交、事件、任务终态（同一事务）
```

## Worker 崩溃与 fencing

```mermaid
sequenceDiagram
    participant A as 旧 Worker A
    participant C as Control Plane/Reaper
    participant D as MySQL
    participant B as 新 Worker B

    A->>C: claim 成功，token=7
    Note over A: 进程被杀死或网络分区
    C->>D: 数据库时间发现 token=7 租约到期
    C->>D: 锁 Task/Node，重检并恢复为 READY
    B->>C: claim
    C->>D: 签发 token=8
    A--xC: 迟到 heartbeat/complete(token=7)
    C-->>A: 409 LeaseConflict
    B->>C: complete(token=8)
    C-->>B: 接受唯一合法结果
```

这里 fencing 只直接保护控制面数据库。外部资源必须自行校验 fence 或业务幂等键，才能阻止旧 Worker 的外部写入。

## Outbox 至少一次发布

```mermaid
flowchart LR
    A[业务事务] -->|同一 DB 事务| B[业务状态]
    A --> C[Outbox PENDING]
    C --> D[Relay 读取到期记录]
    D --> E[RabbitMQ publisher confirm]
    E -->|成功| F[标记 PUBLISHED]
    E -->|失败/超时| G[保留并退避重试]
    E -->|confirm 后进程崩溃| H[稳定 ID 重发]
    H --> I[重复是合法情况]
    I --> J[Worker 原子 claim 做逻辑去重]
```

## SSE 回放与实时统一

```mermaid
flowchart TD
    A[客户端连接 + 鉴权] --> B[游标 = Last-Event-ID / after]
    B --> C[查询 task_id 且 seq > 游标]
    C --> D[按 seq 升序发送]
    D --> E[推进游标]
    E --> F{连接仍开放?}
    F -->|是| G[短暂等待后继续查询]
    G --> C
    F -->|否| H[释放订阅资源]
```

回放和实时使用同一个持久事件查询路径，避免“先查历史、再订阅内存流”之间的事件缝隙。事件保留期外的游标处理属于后续生产化能力。
