# 其他项目接入监控系统方案

## 目标

让其他业务项目尽量不改代码，就能接入当前 SuperBizAgent 的监控与 AIOps 分析体系。

推荐思路是：业务项目只负责正常输出日志，并通过 Spring Boot Actuator 暴露 Prometheus 指标；采集、存储、检索和智能分析都放在外部监控链路完成。

整体链路：

```text
业务项目
  ├─ Actuator 指标 / 健康检查 -> Prometheus -> SuperBizAgent Prometheus Tool
  └─ 标准输出或日志文件 -> 腾讯云 CLS -> CLS MCP Server -> SuperBizAgent MCP Tool
```

## 最简单接入方案

优先采用“三不改”方案：

- 不改业务代码。
- 不引入业务 SDK。
- 不改变业务请求链路。

接入侧只需要完成两件事：

1. 把指标交给 Prometheus。
2. 把日志交给腾讯云 CLS。

SuperBizAgent 后续通过内置 Tool 查询 Prometheus 告警，通过 MCP 查询 CLS 日志。业务项目不需要直接调用 SuperBizAgent。

## 统一命名规范

所有接入项目都建议先确定这几个标签，后续告警、日志检索和 AI 分析都会依赖它们：

```text
app       项目或服务名，例如 order-service
env       环境，例如 dev / test / prod
team      负责团队，例如 payment
instance  实例标识，例如 pod 名、主机名或容器 ID
```

日志和指标里至少要能定位到 `app` 和 `env`。如果能补充 `trace_id`、`request_id`、`user_id`，排查效果会更好，但不是第一阶段必需项。

## 指标接入 Prometheus

### 推荐实现：Spring Boot Actuator 暴露 metrics 端口

目标业务如果是 Spring Boot 项目，推荐直接使用 Spring Boot Actuator 暴露 Prometheus 指标。业务代码不需要改，只需要增加依赖和配置文件。

推荐让每个目标业务暴露一个只给 Prometheus 访问的独立管理端口，例如：

```text
业务端口: 8080
指标端口: 8081
指标路径: /actuator/prometheus
```

### 目标业务配置步骤

如果目标业务还没有 Actuator 和 Prometheus registry，先添加依赖。

Maven 示例：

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

目标业务配置独立管理端口：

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

建议不要把 `8081` 暴露到公网，只允许 Prometheus 所在机器或命名空间访问。

本地验证：

```bash
curl http://目标业务IP:8081/actuator/prometheus
```

能看到类似下面的文本，就说明 Prometheus 可以抓取：

```text
# HELP
# TYPE
jvm_memory_used_bytes{...}
http_server_requests_seconds_count{...}
```

### Prometheus 抓取配置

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


### 告警规则建议

告警必须带上统一标签，尤其是 `app`、`env`、`severity`。

示例：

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







## 日志接入腾讯云 CLS

CLS 是日志采集、存储、检索和分析服务。业务项目不需要集成 CLS SDK，优先通过采集器读取标准输出或日志文件。

### Kubernetes 场景

推荐业务容器把日志输出到 stdout / stderr，由集群侧日志采集器统一采集到 CLS。

接入步骤：

1. 为业务 Pod 添加统一标签，例如 `app=order-service`、`env=prod`。
2. 在 CLS 或集群日志采集配置中选择容器标准输出采集。
3. 将日志投递到对应的 CLS Logset / Topic。
4. 在 CLS 中开启必要索引，至少索引 `app`、`env`、`level`、`trace_id`。

这种方式对业务代码没有侵入，只要求应用正常打印日志。

### 虚机 / 裸机场景

推荐安装腾讯云 LogListener，将业务日志文件采集到 CLS。

接入步骤：

1. 在机器上安装 LogListener。
2. 在 CLS 控制台创建机器组。
3. 将机器组关联到 Log Topic。
4. 配置采集路径，例如 `/var/log/order-service/*.log`。
5. 配置解析方式和索引字段。

如果业务已经写日志文件，这条路径也不需要改代码。

### 日志格式建议

第一阶段不强制改日志格式，但建议逐步统一为单行 JSON，便于 CLS 检索和 MCP 工具分析。

示例：

```json
{"time":"2026-04-30T10:00:00+08:00","level":"ERROR","app":"order-service","env":"prod","trace_id":"abc123","message":"create order failed","error":"timeout"}
```

如果暂时无法改格式，也至少保证日志中能通过关键字或采集标签识别 `app` 和 `env`。




## SuperBizAgent 侧接入方式

### Prometheus

在 SuperBizAgent 配置中设置 Prometheus 地址：

```yaml
prometheus:
  base-url: http://prometheus:9090
  timeout: 10
```

完成后，聊天和 AIOps 流程可以通过内置 Prometheus Tool 查询当前活跃告警。

### CLS MCP

CLS 日志建议通过腾讯云 CLS MCP Server 接入。MCP Server 会把 CLS 的日志检索、指标查询、告警管理等能力包装成模型可调用工具，SuperBizAgent 通过 MCP Client 获取这些工具。

启用方向：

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

MCP 关闭时，SuperBizAgent 仍可正常使用 Prometheus 告警和内部知识库；只是无法通过 MCP 查询外部 CLS 日志。

## 参考资料

- 腾讯云 CLS 产品介绍：<https://www.tencentcloud.com/document/product/614/48904>
- 腾讯云 CLS LogListener / 日志采集说明：<https://www.tencentcloud.com/pdf/document/614/11256>
- 腾讯云 CLS MCP Server：<https://cloud.tencent.com/developer/mcp/server/11710>
- 腾讯云 Cloud Mate MCP 接入说明：<https://cloud.tencent.com/document/product/1816/126492>
