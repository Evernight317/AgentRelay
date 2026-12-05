# 负载与故障实验

## 原则

- 先验证正确性，再做负载；Locust 不能证明 fencing、幂等或崩溃恢复正确。
- 使用 demo 执行器测量平台开销，不能把结果写成 LLM 推理性能。
- 每次报告记录 CPU、内存、JDK/Python、数据库、RabbitMQ、Worker 数、并发用户、持续时间、样本量和错误率。
- CSV 是原始输出；汇总时区分创建任务、查询任务和健康检查。
- 默认不提交包含任务内容的原始结果。

## 短时冒烟实验

```powershell
D:\tool\runtimes\agentrelay-loadtest\Scripts\python.exe -m locust `
  -f loadtest/locustfile.py --host http://localhost:8080 `
  --users 10 --spawn-rate 2 --run-time 30s --headless `
  --csv loadtest/results/smoke
```

## 进程崩溃恢复

先启动控制面，但不要预先启动其他 Worker，然后运行：

```powershell
worker\.venv\Scripts\python.exe scripts/fault_injection.py `
  --python worker\.venv\Scripts\python.exe --runs 3
```

脚本每次启动自己拥有的 Worker A，在节点进入 LEASED 后强制杀死，再启动 Worker B。断言：

- 任务最终成功；
- 节点至少使用两次 attempt；
- 事件序号从 1 开始连续且无重复；
- 输出 kill-to-success 实测时间。

该时间包含任务剩余 demo 步骤，不是纯粹的 Reaper 延迟，也不是生产 SLA。需要更细粒度指标时，应分别测量“杀死到重新领取”和“重新领取到完成”。
