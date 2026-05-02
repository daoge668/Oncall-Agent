# SuperBizAgent 项目说明

## 项目定位

SuperBizAgent 是一个基于 Spring Boot、Spring AI 和 LangGraph4j 的智能 OnCall / 企业运维助手。项目围绕聊天式交互、内部知识库检索、运维告警分析、工具调用和会话记忆构建，面向需要快速查询文档、理解告警、辅助排障的业务或运维场景。

核心能力包括：

- 用户注册、登录、当前用户信息获取和退出登录。
- 普通聊天和流式聊天。
- 多轮会话历史保存和滚动摘要压缩。
- 文档上传、切片、向量化、Milvus 入库和 RAG 检索。
- 可选 RAG 重排序，支持 DashScope rerank 或本地 ONNX CrossEncoder。
- Prometheus 活跃告警查询。
- AIOps 告警分析报告生成。
- 本地 Tool 与外部 MCP Tool 的统一工具调用体系。
- 静态 Web 前端页面，包含登录注册、聊天、历史会话、文件上传和 AIOps 入口。

## 技术栈

- Java 17
- Spring Boot 3.2.0
- Spring Security + JWT
- Spring AI
- LangGraph4j
- DashScope Chat / Embedding / Rerank
- MySQL 8.0
- Redis 7
- Milvus 2.5
- MinIO + Etcd
- Prometheus
- 可选 MCP Client

## 本地启动流程

### 启动 Docker 基础设施

在项目根目录执行：

```bash
docker compose -f vector-database.yml up -d
```

该命令会启动 MySQL、Redis、Prometheus、Milvus、Etcd、MinIO 和 Attu。

查看容器状态：

```bash
docker ps
```

主要容器：

```text
super-biz-agent-mysql
super-biz-agent-redis
super-biz-agent-prometheus
milvus-standalone
milvus-etcd
milvus-minio
milvus-attu
```

### 服务连接信息

MySQL：

```text
地址: localhost
端口: 3306
数据库: super_biz_agent
用户名: root
密码: root
容器名: super-biz-agent-mysql
数据目录: ./volumes/mysql
初始化 SQL: ./sql/schema.sql
```

Redis：

```text
地址: localhost
端口: 6379
密码: 无
容器名: super-biz-agent-redis
数据目录: ./volumes/redis
```

Prometheus：
```text
地址: http://localhost:9090
容器名: super-biz-agent-prometheus
配置: ./prometheus/prometheus.yml
告警规则: ./prometheus/msgcenter-alert-rules.yml
```

Milvus 向量数据库：

```text
地址: localhost
端口: 19530
用户名: 空
密码: 空
数据库: default
容器名: milvus-standalone
数据目录: ./volumes/milvus
健康检查: http://localhost:9091/healthz
```

Attu Milvus 管理界面：

```text
访问地址: http://localhost:8000
Docker 网络内 Milvus 地址: standalone:19530
```

Milvus 使用的 MinIO：

```text
API 地址: http://localhost:9000
控制台: http://localhost:9001
Access key: minioadmin
Secret key: minioadmin
容器名: milvus-minio
数据目录: ./volumes/minio
```

Milvus 使用的 Etcd：

```text
容器名: milvus-etcd
数据目录: ./volumes/etcd
```

### 启动 Spring Boot 应用

当前 Docker Compose 中 MySQL 使用 `3306` 端口，Redis 没有密码。如果 `src/main/resources/application.yml` 里仍然配置的是 MySQL `3307` 或 Redis 密码 `123456`，启动应用时需要用命令行参数临时覆盖：

```bash
mvn spring-boot:run -Dspring-boot.run.arguments="--spring.datasource.url=jdbc:mysql://localhost:3306/super_biz_agent?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true --spring.data.redis.password= --milvus.host=localhost --milvus.port=19530"
```

应用访问地址：

```text
http://localhost:9900
```

### Windows PowerShell 后台启动方式

```powershell
$outLog = Join-Path (Get-Location) 'app-run.log'
$errLog = Join-Path (Get-Location) 'app-run.err.log'
$args = @(
  'spring-boot:run',
  '-Dspring-boot.run.arguments=--spring.datasource.url=jdbc:mysql://localhost:3306/super_biz_agent?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true --spring.data.redis.password= --milvus.host=localhost --milvus.port=19530'
)
Start-Process -FilePath 'mvn' -ArgumentList $args -WorkingDirectory (Get-Location) -RedirectStandardOutput $outLog -RedirectStandardError $errLog -WindowStyle Hidden
```

日志文件：

```text
app-run.log
app-run.err.log
```

停止应用：

```powershell
Get-NetTCPConnection -LocalPort 9900 -ErrorAction SilentlyContinue |
  Where-Object State -eq Listen |
  ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }
```

### 常用检查命令

```bash
curl http://localhost:9900
curl http://localhost:9091/healthz
curl http://localhost:9090/-/ready
docker ps
docker exec -it super-biz-agent-mysql mysql -uroot -proot super_biz_agent
docker exec -it super-biz-agent-redis redis-cli ping
```

### 停止 Docker 基础设施

停止容器但保留数据：

```bash
docker compose -f vector-database.yml down
```

数据会保留在以下目录：

```text
./volumes/mysql
./volumes/redis
./volumes/milvus
./volumes/etcd
./volumes/minio
```

## 应用配置

聊天、Embedding、文档上传入库、RAG、重排序等功能需要配置 DashScope API Key：

```yaml
spring:
  ai:
    dashscope:
      api-key: your-dashscope-api-key

dashscope:
  api:
    key: your-dashscope-api-key
```

生产环境请配置足够强的 JWT Secret：

```yaml
jwt:
  secret: change-this-secret-to-at-least-32-bytes-long
  expire-minutes: 120
```

Prometheus 地址：

```yaml
prometheus:
  base-url: http://localhost:9090
  timeout: 10
```

会话上下文摘要配置：

```yaml
chat:
  context:
    recent-pairs: 5
    compress-after-pairs: 1
    summary-max-token: 12000
    summary-enabled: true
```

含义：

- `recent-pairs`：最近保留多少轮原文对话进入 prompt。
- `compress-after-pairs`：每次压缩多少轮较早对话。
- `summary-max-token`：摘要模型最大输出 token。
- `summary-enabled`：是否启用滚动摘要。

## 用户认证

项目提供基础用户账号体系：

- 注册
- 登录
- 获取当前用户信息
- 退出登录

认证机制基于 JWT。后端对受保护接口统一鉴权；用户退出时会将 token 的 `jti` 写入 Redis 黑名单，避免退出后的 token 继续使用。

所有 `/api/**` 接口除 `/api/auth/**` 外都需要：

```text
Authorization: Bearer <token>
```

## 智能聊天

核心聊天能力支持普通问答和流式问答：

- 普通接口：`POST /api/chat`
- 流式接口：`POST /api/chat_stream`

聊天过程中，Agent 可以调用工具完成：

- 当前时间查询。
- 内部文档检索。
- Prometheus 活跃告警查询。
- 可选外部 MCP 工具调用。

系统会将滚动摘要和近期原文对话带入系统提示词，使多轮对话能延续上下文。流式聊天会通过 SSE 按 chunk 返回 `content`，工具调用过程会返回 `status`。

## 会话历史

会话和消息保存在 MySQL。支持：

- 查看会话列表。
- 读取历史消息。
- 删除会话。
- 清空指定会话内容。

长对话通过滚动摘要压缩：较早的对话会被合并为摘要，近期消息保留原文。原始消息不会因为压缩而删除。

主要接口：

```text
GET    /api/chat/sessions
GET    /api/chat/sessions/{sessionId}/messages
GET    /api/chat/session/{sessionId}
POST   /api/chat/clear
DELETE /api/chat/sessions/{sessionId}
```

## 知识库 / RAG

知识库 / RAG 是连接“内部资料”和“智能问答”的核心链路。目标是让 Agent 不只依赖模型自身知识，而是能够检索上传到项目的内部文档，并把相关片段作为回答依据。

流程分为两个阶段：

1. 文档入库：用户上传 `.txt`、`.md` 等文本文件后，系统保存文件，将内容切分成适合检索的小片段，生成向量并写入 Milvus。
2. 问答检索：用户提出与内部流程、技术指南、最佳实践或运维手册相关的问题时，Agent 调用内部文档查询工具，系统将问题向量化，到 Milvus 检索相似片段，再交给模型组织回答。

当前能力：

- 支持上传 `.txt`、`.md` 等文本类资料。
- 支持按文档标题、段落和长度切片，尽量保留语义完整性。
- 使用 DashScope Embedding 生成文本向量。
- 将文档片段、原文内容和元数据写入 Milvus。
- 支持相似度检索。
- 支持可选重排序。
- 可作为聊天和 AIOps 的本地 Tool 使用。

重排序支持：

- `none`：不启用重排序。
- `dashscope`：使用 DashScope rerank。
- `local`：使用本地 ONNX CrossEncoder。

当重排序失败且配置允许时，系统可回退到原始向量检索顺序。

## AIOps 运维分析

AIOps 是项目面向运维排障的核心业务场景。它不是普通聊天，而是围绕真实告警做结构化分析：先读取告警，再结合工具收集证据，最后生成 Markdown 告警分析报告。

主要流程：

1. 告警读取：通过 Prometheus 查询当前活跃告警，获取告警名称、级别、目标服务、触发时间、状态、标签和注解等信息。
2. 多 Agent 分析：基于 LangGraph4j 组织 Planner、Router、Executor 的闭环，让 Agent 先规划排查步骤，再执行工具查询，并根据结果继续调整分析方向。
3. 报告生成：流程完成或无法继续时，输出面向运维人员的 Markdown 报告，包含告警清单、症状描述、证据、根因结论、处理建议和风险评估。

当前能力：

- 查询 Prometheus 当前活跃告警。
- 结合内部文档检索，为告警处理提供流程或手册依据。
- 接入可选 MCP 工具，用于扩展日志系统或外部平台查询能力。
- 通过流式接口把分析过程和最终报告返回前端。
- 工具失败、无告警、无日志证据时要求如实说明，不编造结果。

接口：

```text
POST /api/ai_ops
```

## Tool 与 MCP 调用体系

项目里的工具体系分成两类：

1. 本地 Tool：由项目代码直接提供，适合稳定、内置、与当前系统强相关的能力。
2. MCP Tool：由外部 MCP Server 提供，适合接入日志平台、云厂商服务、第三方系统或后续扩展工具。

当前本地 Tool：

- `getCurrentDateTime`：查询当前时间。
- `queryInternalDocs`：查询内部知识库。
- `queryPrometheusAlerts`：查询 Prometheus 当前活跃告警。

当前 msgcenter 第一版接入只暴露 Actuator、HTTP、发送入口、投递结果和重试计数指标；不通过 mapper 查询业务表，因此暂不提供队列积压类告警。

MCP 在配置中预留了客户端接入能力，默认关闭。示例配置：

```yaml
spring:
  ai:
    mcp:
      client:
        enabled: true
        name: tencent-mcp-server
        type: ASYNC
        request-timeout: 60s
        sse:
          connections:
            tencent-cls:
              url: https://mcp-api.tencent-cloud.com
              sse-endpoint: /sse/your-endpoint
```

本地启用 CLS MCP 时不要把真实 endpoint 或鉴权信息提交到代码，使用环境变量覆盖：

```powershell
$env:SUPERBIZ_MCP_ENABLED="true"
$env:TENCENT_CLS_MCP_URL="https://mcp-api.tencent-cloud.com"
$env:TENCENT_CLS_MCP_SSE_ENDPOINT="/sse/your-endpoint"
```

当 MCP 关闭时，项目提供空的 `ToolCallbackProvider` 兜底，聊天和 AIOps 仍然可以使用本地 Tool。启用 MCP 后，外部工具会通过 `ToolCallbackProvider` 暴露给 Agent，与本地 Tool 一起进入统一工具集合。

设计边界：

- 本地 Tool 适合知识库、监控、时间等稳定能力。
- MCP Tool 适合云日志、工单、CMDB、告警平台或其他远程服务。
- Agent 只看到统一工具集合，不需要关心工具来源。
- MCP 不可用时应保持降级，而不是阻断核心聊天。

## 前端页面

前端是静态 Web 页面，访问地址：

```text
http://localhost:9900
```

页面能力：

- 登录注册。
- 聊天输入。
- 普通 / 流式模式切换。
- 历史会话列表。
- 文件上传。
- AIOps 入口。

前端会保存登录状态，并通过后端接口完成会话、上传和运维分析等操作。

## 其他业务项目接入监控体系

目标是让其他业务项目尽量不改代码，就能接入 SuperBizAgent 的监控与 AIOps 分析体系。

推荐思路：

```text
业务项目
  ├─ Actuator 指标 / 健康检查 -> Prometheus -> SuperBizAgent Prometheus Tool
  └─ 标准输出或日志文件 -> 腾讯云 CLS -> CLS MCP Server -> SuperBizAgent MCP Tool
```

优先采用“三不改”方案：

- 不改业务代码。
- 不引入业务 SDK。
- 不改变业务请求链路。

接入侧只需要完成两件事：

1. 把指标交给 Prometheus。
2. 把日志交给腾讯云 CLS。

SuperBizAgent 后续通过内置 Prometheus Tool 查询告警，通过 MCP 查询 CLS 日志。业务项目不需要直接调用 SuperBizAgent。

### 统一命名规范

所有接入项目建议统一这些标签：

```text
app       项目或服务名，例如 order-service
env       环境，例如 dev / test / prod
team      负责团队，例如 payment
instance  实例标识，例如 pod 名、主机名或容器 ID
```

日志和指标里至少要能定位到 `app` 和 `env`。如果能补充 `trace_id`、`request_id`、`user_id`，排查效果会更好。

### 指标接入 Prometheus

Spring Boot 业务项目推荐使用 Actuator 暴露 Prometheus 指标。业务代码通常不需要改，只需增加依赖和配置。

Maven 依赖：

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
```

推荐管理端口：

```text
业务端口: 8080
指标端口: 8081
指标路径: /actuator/prometheus
```

配置示例：

```yaml
management:
  server:
    port: 8081
  endpoints:
    web:
      exposure:
        include: health,prometheus
  endpoint:
    health:
      probes:
        enabled: true
```

本地验证：

```bash
curl http://目标业务IP:8081/actuator/prometheus
```

Prometheus 抓取配置示例：

```yaml
scrape_configs:
  - job_name: order-service
    metrics_path: /actuator/prometheus
    static_configs:
      - targets:
          - 10.0.0.12:8081
        labels:
          app: order-service
          env: prod
          team: payment
```

告警规则示例：

```yaml
groups:
  - name: order-service
    rules:
      - alert: ServiceUnavailable
        expr: up{app="order-service", env="prod"} == 0
        for: 2m
        labels:
          severity: critical
          app: order-service
          env: prod
        annotations:
          summary: "order-service 不可用"
          description: "order-service 在 prod 环境连续 2 分钟无法被 Prometheus 抓取。"
```

SuperBizAgent 的 Prometheus Tool 会读取当前活跃告警，AIOps 报告会优先使用这些标签和注解组织问题背景。

### 日志接入腾讯云 CLS

CLS 是日志采集、存储、检索和分析服务。业务项目不需要集成 CLS SDK，优先通过采集器读取标准输出或日志文件。

Kubernetes 场景：

1. 为业务 Pod 添加统一标签，例如 `app=order-service`、`env=prod`。
2. 在 CLS 或集群日志采集配置中选择容器标准输出采集。
3. 将日志投递到对应的 CLS Logset / Topic。
4. 在 CLS 中开启必要索引，至少索引 `app`、`env`、`level`、`trace_id`。

虚机 / 裸机场景：

1. 在机器上安装 LogListener。
2. 在 CLS 控制台创建机器组。
3. 将机器组关联到 Log Topic。
4. 配置采集路径，例如 `/var/log/order-service/*.log`。
5. 配置解析方式和索引字段。

日志格式建议逐步统一为单行 JSON：

```json
{"time":"2026-04-30T10:00:00+08:00","level":"ERROR","app":"order-service","env":"prod","trace_id":"abc123","message":"create order failed","error":"timeout"}
```

如果暂时无法改格式，也至少保证日志中能通过关键字或采集标签识别 `app` 和 `env`。

### SuperBizAgent 侧接入配置

Prometheus：

```yaml
prometheus:
  base-url: http://prometheus:9090
  timeout: 10
```

CLS MCP：

```yaml
spring:
  ai:
    mcp:
      client:
        enabled: true
        name: tencent-mcp-server
        type: ASYNC
        request-timeout: 60s
        sse:
          connections:
            tencent-cls:
              url: https://mcp-api.tencent-cloud.com
              sse-endpoint: /sse/your-endpoint
```

实际 endpoint、鉴权方式和权限范围以腾讯云 MCP 控制台或官方文档为准。建议给 MCP 使用最小权限账号，只允许查询目标 CLS Logset / Topic。

MCP 关闭时，SuperBizAgent 仍可正常使用 Prometheus 告警和内部知识库，只是无法通过 MCP 查询外部 CLS 日志。

## 参考资料

- 腾讯云 CLS 产品介绍：<https://www.tencentcloud.com/document/product/614/48904>
- 腾讯云 CLS LogListener / 日志采集说明：<https://www.tencentcloud.com/pdf/document/614/11256>
- 腾讯云 CLS MCP Server：<https://cloud.tencent.com/developer/mcp/server/11710>
- 腾讯云 Cloud Mate MCP 接入说明：<https://cloud.tencent.com/document/product/1816/126492>
