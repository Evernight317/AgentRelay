# 公共 API 使用示例

以下示例使用本地开发凭据 `dev-api-key`。生产部署必须通过环境变量替换默认密钥。

## 创建幂等 DAG 任务

```bash
curl -X POST http://localhost:8080/api/v1/tasks \
  -H 'X-API-Key: dev-api-key' \
  -H 'Idempotency-Key: report-2026-0001' \
  -H 'Content-Type: application/json' \
  -d '{
    "goal": "Run a deterministic four-node workflow",
    "nodes": [
      {"key":"prepare","type":"demo","payload":{"steps":3},"dependsOn":[],"maxAttempts":3},
      {"key":"left","type":"demo","payload":{"steps":3},"dependsOn":["prepare"],"maxAttempts":3},
      {"key":"right","type":"demo","payload":{"steps":3},"dependsOn":["prepare"],"maxAttempts":3},
      {"key":"join","type":"demo","payload":{"steps":3},"dependsOn":["left","right"],"maxAttempts":3}
    ]
  }'
```

相同租户、相同幂等键和相同规范化请求会返回原任务；同一幂等键对应不同请求体会返回 409。不同租户之间互不复用任务或事件。

省略 `nodes` 时会创建一个 `demo/main` 节点，其 payload 包含原始 goal。真实 Agent 可提交 `openai` 类型并在 Worker 配置模型服务；没有模型配置时不会伪造模型响应。

## 查询任务

```bash
curl http://localhost:8080/api/v1/tasks/TASK_ID -H 'X-API-Key: dev-api-key'
```

响应包含任务状态、节点状态、尝试次数、Checkpoint/结果以及等待审批数量。审批是节点级状态，其他无依赖的并行节点仍可执行。

## 事件游标与 SSE

```bash
curl 'http://localhost:8080/api/v1/tasks/TASK_ID/events?after=0&limit=100' \
  -H 'X-API-Key: dev-api-key'

curl -N http://localhost:8080/api/v1/tasks/TASK_ID/stream \
  -H 'X-API-Key: dev-api-key' \
  -H 'Last-Event-ID: 0'
```

每个 SSE 事件使用任务内递增的 `id`。重连时发送最后收到的 ID；服务会从持久事件表读取后续事件。客户端仍应保存并按 `(taskId, eventId)` 去重。

## 审批

当节点进入 `WAITING_APPROVAL` 后，Worker 已释放租约。批准或拒绝：

```bash
curl -X POST http://localhost:8080/api/v1/tasks/TASK_ID/nodes/NODE_ID/approval \
  -H 'X-API-Key: dev-api-key' -H 'Content-Type: application/json' \
  -d '{"approved":true,"comment":"reviewed by operator"}'
```

批准后节点重新进入 READY，Worker 再次领取并获得新的 fencing token，从最近 Checkpoint 恢复。重复或冲突的审批不会被静默覆盖。

## 取消

```bash
curl -X POST http://localhost:8080/api/v1/tasks/TASK_ID/cancel -H 'X-API-Key: dev-api-key'
```

取消使控制面不再接受旧 Worker 的提交，并取消其尚未完成的节点。它不能撤销已经发生的外部副作用，也不等同于任意外部进程已立即停止。

## 健康与指标

- `GET /actuator/health`
- `GET /actuator/metrics`
- `GET /actuator/prometheus`

健康与指标端点是否应对外公开由部署环境决定；生产环境应通过网络策略或管理端口隔离。
