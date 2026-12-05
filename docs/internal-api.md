# Worker 内部 API 契约

所有 `/internal/v1/**` 请求必须携带 `X-Worker-Token`。所有修改操作使用 Worker ID 和 fencing token 做乐观租约校验；令牌不匹配、租约过期或节点状态不允许时返回 HTTP 409。

## 领取节点

`POST /internal/v1/claims`

```json
{
  "workerId": "worker-01",
  "supportedTypes": ["demo", "openai"],
  "leaseSeconds": 30
}
```

无节点返回 204；成功返回 200：

```json
{
  "nodeId": "uuid",
  "taskId": "uuid",
  "nodeKey": "main",
  "nodeType": "demo",
  "payload": "{}",
  "dependencies": [],
  "checkpoint": null,
  "fencingToken": 1,
  "attempt": 1,
  "maxAttempts": 3,
  "leaseExpiresAt": "2026-12-06T00:00:30Z"
}
```

## 续租

`POST /internal/v1/leases/{nodeId}/heartbeat`

```json
{"workerId":"worker-01","fencingToken":1,"leaseSeconds":30}
```

## 保存 Checkpoint / 请求审批

`PUT /internal/v1/nodes/{nodeId}/checkpoint`

```json
{
  "workerId":"worker-01",
  "fencingToken":1,
  "checkpoint":"{\"step\":2}",
  "awaitingApproval":false
}
```

`awaitingApproval=true` 会释放租约并使节点等待审批；审批后 Worker 重新领取，并从该 Checkpoint 继续。

## 完成与失败

- `POST /internal/v1/nodes/{nodeId}/complete`
- `POST /internal/v1/nodes/{nodeId}/fail`

```json
{"workerId":"worker-01","fencingToken":1,"result":"{\"answer\":\"ok\"}"}
```

```json
{"workerId":"worker-01","fencingToken":1,"error":"temporary error","retryable":true}
```

## 工具调用登记

`POST /internal/v1/tool-calls:prepare`

```json
{
  "nodeId":"uuid",
  "workerId":"worker-01",
  "fencingToken":1,
  "callKey":"write-report",
  "toolName":"file.write",
  "requestHash":"sha256-hex",
  "idempotent":true
}
```

返回 `callId`、`shouldExecute`、`status` 和已有的 `result`。相同逻辑调用参数哈希不一致返回 409。仅声明为幂等的工具可以在上次结果未知时重试。

`POST /internal/v1/tool-calls/{callId}/complete`

```json
{"nodeId":"uuid","workerId":"worker-01","fencingToken":1,"result":"{}"}
```

## 公共任务 API

公共 `/api/v1/**` 使用 `X-API-Key`。创建任务还需要 `Idempotency-Key`，租户由服务端 API Key 配置决定，不信任客户端自行声明的租户。
