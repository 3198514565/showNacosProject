# ShowNacos · 个人项目门户

一个「作品集 + 基础设施监控」二合一的个人网站：网格化展示我开发的项目，并实时读取 Nacos 注册中心，展示每个微服务的实例数量与健康状态。

- 前端：Vue 3 + Vite + Tailwind CSS + Lucide Icons，支持亮色 / 暗色主题
- 后端：Java 17 + Spring Boot 3.2 + Nacos OpenAPI
- 仓库同时包含一套 Spring Cloud Alibaba 微服务演示（库存 / 账户 / Seata 分布式事务）

![Vue](https://img.shields.io/badge/Vue-3-42b883?logo=vue.js&logoColor=white)
![Vite](https://img.shields.io/badge/Vite-6-646cff?logo=vite&logoColor=white)
![Tailwind CSS](https://img.shields.io/badge/Tailwind_CSS-3.4-38bdf8?logo=tailwindcss&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.2-6db33f?logo=springboot&logoColor=white)
![Nacos](https://img.shields.io/badge/Nacos-2.x-1f6feb)

---

## 界面预览

> 以下为截图占位，运行项目后把图片放到 `docs/screenshots/` 下即可替换。

| 亮色模式 | 暗色模式 |
| --- | --- |
| ![亮色模式首页](docs/screenshots/home-light.png) | ![暗色模式首页](docs/screenshots/home-dark.png) |

![微服务监控区](docs/screenshots/monitor.png)

---

## 功能特性

### 项目导航

- 卡片式网格布局（桌面 3 列 / 平板 2 列 / 移动端 1 列）
- 每张卡片包含图标、名称、一句话简介、技术栈标签
- Hover 悬浮动效：上浮、边框高亮、渐变光晕、图标反色
- 每张卡片提供 `[在线预览]` 与 `[源码]` 两个入口
- 亮色 / 暗色主题一键切换，选择结果写入 `localStorage`，首屏无闪白

### 微服务监控

- 后端通过 Nacos OpenAPI 拉取服务列表与实例列表，无需引入 Nacos SDK
- 展示服务名、分组、实例数量、健康实例数、UP / DOWN 状态与实例地址
- 异常服务自动排在列表最前面
- 前端每 30 秒自动刷新，可关闭自动刷新并手动刷新
- Nacos 不可达时后端降级返回 `available: false`，页面给出明确提示而不是 500
- 支持 Nacos 鉴权（用户名 / 密码），令牌自动缓存与续期
- 未启动后端时可通过 Mock 数据直接预览完整界面

---

## 技术栈

| 层次 | 技术 |
| --- | --- |
| 前端框架 | Vue 3（`<script setup>`） |
| 构建工具 | Vite 6 |
| 样式 | Tailwind CSS 3.4（`darkMode: 'class'`） |
| 图标 | Lucide Vue Next |
| 后端框架 | Spring Boot 3.2.12 / Java 17 |
| 服务发现 | Nacos 2.x（OpenAPI v1） |
| 接口文档 | springdoc-openapi（Swagger UI） |
| 微服务演示 | Spring Cloud Alibaba 2023、Seata、MyBatis-Plus、Redis、Redisson |

---

## 系统架构

```mermaid
flowchart LR
    U[浏览器] --> F["frontend<br/>Vue 3 :5173"]
    F -->|GET /api/monitor/services| M["monitor-service<br/>Spring Boot :8088"]
    M -->|Nacos OpenAPI| N["Nacos Server :8848"]
    N --- A[account-service :8083]
    N --- S[stock-service :8082]
    N --- O[order-service]
    N --- P[payment-service]
```

`monitor-service` 本身不注册到 Nacos，只作为只读消费者调用 OpenAPI，因此不会出现在监控列表中。

---

## 目录结构

```text
show-nacos/
├── common/                  # 公共模块：统一响应 Result、异常处理、服务间 DTO
├── stock-service/           # 库存服务：Redis 缓存 + Redisson 分布式锁 + Seata 分支事务
├── account-service/         # 账户服务：余额扣减，参与 Seata AT 全局事务
├── monitor-service/         # 个人站点后端：Nacos OpenAPI 监控接口
│   └── src/main/java/com/shownacos/monitor/
│       ├── client/          # Nacos OpenAPI 客户端与响应 DTO
│       ├── config/          # 监控配置、跨域配置
│       ├── controller/      # /api/monitor/services
│       ├── service/         # 服务状态聚合与降级
│       └── vo/              # 前端响应模型
├── frontend/                # 个人站点前端
│   └── src/
│       ├── api/             # 后端接口封装
│       ├── components/      # ProjectCard / ServiceMonitor / ThemeToggle
│       ├── composables/     # 主题切换
│       └── data/            # 项目卡片数据 + Mock 监控数据
├── docs/screenshots/        # 截图占位目录
├── pom.xml                  # Maven 聚合工程
└── README.md
```

---

## 数据模型

### 1. 前端项目卡片

每个项目对应一个对象，`icon` 使用 `lucide-vue-next` 的图标名，`accent` 控制卡片主色。

```json
{
  "id": "stock-service",
  "name": "库存服务",
  "description": "高并发扣减场景：Redis 缓存热点库存，Redisson 分布式锁兜底。",
  "icon": "Database",
  "tags": ["Redis", "Redisson", "MyBatis-Plus"],
  "demoUrl": "http://localhost:8082/swagger-ui.html",
  "repoUrl": "https://github.com/yourname/show-nacos/tree/main/stock-service",
  "accent": "amber",
  "badge": "NEW"
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | string | 唯一标识，用于 `v-for` 的 key |
| `name` | string | 项目名称 |
| `description` | string | 一句话简介 |
| `icon` | string | Lucide 图标名，见 `ProjectCard.vue` 的 `iconMap` |
| `tags` | string[] | 技术栈标签 |
| `demoUrl` | string | 线上 Demo 地址，空字符串时显示「暂无预览」 |
| `repoUrl` | string | GitHub 仓库地址 |
| `accent` | string | 主色：`sky` / `violet` / `emerald` / `amber` / `rose` / `indigo` |
| `badge` | string? | 可选角标，如 `LIVE`、`NEW` |

### 2. 微服务监控响应

`GET /api/monitor/services` 返回统一结构，`code === 0` 表示成功：

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "available": true,
    "message": null,
    "namespace": "",
    "group": "DEFAULT_GROUP",
    "totalServices": 2,
    "upServices": 1,
    "downServices": 1,
    "updatedAt": "2026-11-14T14:05:12.345Z",
    "services": [
      {
        "name": "stock-service",
        "groupName": "DEFAULT_GROUP",
        "instanceCount": 2,
        "healthyCount": 2,
        "status": "UP",
        "instances": [
          {
            "instanceId": "192.168.1.11#8082#DEFAULT#DEFAULT_GROUP@@stock-service",
            "ip": "192.168.1.11",
            "port": 8082,
            "healthy": true,
            "enabled": true,
            "clusterName": "DEFAULT",
            "weight": 1.0
          }
        ]
      },
      {
        "name": "payment-service",
        "groupName": "DEFAULT_GROUP",
        "instanceCount": 1,
        "healthyCount": 0,
        "status": "DOWN",
        "instances": [
          {
            "instanceId": "192.168.1.14#8084#DEFAULT#DEFAULT_GROUP@@payment-service",
            "ip": "192.168.1.14",
            "port": 8084,
            "healthy": false,
            "enabled": true,
            "clusterName": "DEFAULT",
            "weight": 1.0
          }
        ]
      }
    ]
  },
  "timestamp": 1763129112345
}
```

状态规则：

| 状态 | 含义 |
| --- | --- |
| `UP` | 至少存在一个 `healthy && enabled` 的实例 |
| `DOWN` | 服务已注册，但没有健康的实例 |
| `UNKNOWN` | 查询该服务的实例列表失败 |

`available: false` 表示 Nacos 整体不可达，此时 `services` 为空数组，`message` 为失败原因。

---

## 快速开始

### 环境要求

- JDK 17+
- Maven 3.8+
- Node.js 18+（推荐 20+）
- Nacos 2.2+（本地或远程均可）

> 只体验界面和监控功能时，不需要 MySQL / Redis / Seata；它们仅用于 stock-service、account-service 的完整演示。

### 1. 启动 Nacos

```bash
docker run -d --name nacos \
  -p 8848:8848 -p 9848:9848 \
  -e MODE=standalone \
  nacos/nacos-server:v2.3.2
```

控制台地址：<http://localhost:8848/nacos>

### 2. 启动后端监控服务

```bash
# 在仓库根目录执行
mvn clean package -DskipTests
java -jar monitor-service/target/monitor-service-1.0.0.jar
```

也可以在 IDE 中直接运行 `com.shownacos.monitor.MonitorServiceApplication`。

验证接口：

```bash
curl http://localhost:8088/api/monitor/services
```

Swagger UI：<http://localhost:8088/swagger-ui.html>

### 3. 启动前端

```bash
cd frontend
npm install
npm run dev
```

访问 <http://localhost:5173>。

开发环境默认使用 Mock 数据（`frontend/.env.development` 中 `VITE_USE_MOCK=true`），因此不启动后端也能看到完整界面。

需要联调真实 Nacos 数据时，在 `frontend/` 下新建 `.env.development.local`（优先级高于 `.env.development`）：

```dotenv
VITE_USE_MOCK=false
```

Vite 已将 `/api` 代理到 `http://127.0.0.1:8088`，无需额外配置跨域。

### 4. 生产构建

```bash
cd frontend
npm run build
# 产物位于 frontend/dist，可交给 Nginx 托管
```

Nginx 参考配置：

```nginx
server {
    listen 80;
    server_name your-domain.com;

    root /var/www/showcase;
    index index.html;

    location / {
        try_files $uri $uri/ /index.html;
    }

    location /api/ {
        proxy_pass http://127.0.0.1:8088;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
    }
}
```

---

## 配置说明

### monitor-service

配置文件：`monitor-service/src/main/resources/application.yml`

| 配置项 | 环境变量 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `nacos.monitor.server-addr` | `NACOS_ADDR` | `127.0.0.1:8848` | Nacos 地址，可带 `http(s)://` |
| `nacos.monitor.namespace` | `NACOS_NAMESPACE` | 空（public） | 命名空间 ID |
| `nacos.monitor.group` | `NACOS_GROUP` | `DEFAULT_GROUP` | 服务分组 |
| `nacos.monitor.username` | `NACOS_USERNAME` | 空 | Nacos 开启鉴权时填写 |
| `nacos.monitor.password` | `NACOS_PASSWORD` | 空 | Nacos 开启鉴权时填写 |
| `nacos.monitor.page-size` | - | `100` | 服务 / 实例分页大小 |
| `app.cors.allowed-origins` | `CORS_ALLOWED_ORIGINS` | `http://localhost:5173` | 允许的前端来源，逗号分隔 |

### 数据库（stock-service / account-service）

两个依赖 MySQL 的服务共用 `show_nacos` 库，表为 `t_stock`、`t_account`，并包含 Seata 所需的 `undo_log` 表。初始化脚本见 [docs/sql/init.sql](docs/sql/init.sql)：

```bash
mysql -uroot -p < docs/sql/init.sql
```

| 配置项 | 环境变量 | 默认值 |
| --- | --- | --- |
| 主机 | `MYSQL_HOST` | `localhost` |
| 端口 | `MYSQL_PORT` | `3306` |
| 数据库 | `MYSQL_DATABASE` | `show_nacos` |
| 用户名 | `MYSQL_USERNAME` | `root` |
| 密码 | `MYSQL_PASSWORD` | `root` |

### frontend

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `VITE_USE_MOCK` | 开发环境 `true` | 是否使用内置演示数据 |
| `VITE_API_BASE` | 空 | 后端地址前缀；留空走同源 / Vite 代理 |

---

## 接口说明

### 获取微服务状态总览

```http
GET /api/monitor/services
```

```bash
curl -s http://localhost:8088/api/monitor/services | jq
```

实现要点：

1. [NacosOpenApiClient](monitor-service/src/main/java/com/shownacos/monitor/client/NacosOpenApiClient.java) 调用 `GET /nacos/v1/ns/service/list` 分页拉取服务名
2. 再调用 `GET /nacos/v1/ns/instance/list` 获取每个服务的实例
3. [NacosMonitorService](monitor-service/src/main/java/com/shownacos/monitor/service/NacosMonitorService.java) 统计健康实例数并计算 `UP / DOWN`，异常服务前置排序
4. 请求 Nacos 失败时降级为 `available: false`，由前端展示提示

如果使用 Nacos Java SDK（`com.alibaba.nacos:nacos-client`），等价逻辑是：

```java
NamingService naming = NamingFactory.createNamingService(properties);
List<String> services = naming.getServicesOfServer(1, 100).getData();
List<Instance> instances = naming.getAllInstances(serviceName);
```

本项目选择 OpenAPI 是为了让 `monitor-service` 保持轻量，不引入 Nacos 客户端与 Spring Cloud 依赖。

---

## 常见问题

**Q：页面显示「无法获取监控数据」？**
确认 `monitor-service` 已在 8088 端口启动；开发环境可先用 `VITE_USE_MOCK=true` 查看界面。

**Q：服务状态一直是 DOWN？**
该服务已注册但实例心跳不健康，或实例被手动下线（`enabled=false`）。到 Nacos 控制台「服务管理 → 服务列表」查看实例详情。

**Q：Nacos 开启了鉴权怎么办？**
配置 `NACOS_USERNAME`、`NACOS_PASSWORD`，客户端会自动调用 `/nacos/v1/auth/login` 获取并缓存 `accessToken`。

**Q：使用了自定义命名空间？**
把命名空间 **ID**（不是名称）配置到 `NACOS_NAMESPACE`。

**Q：生产环境跨域报错？**
把前端域名加入 `CORS_ALLOWED_ORIGINS`，或使用 Nginx 同源反向代理（推荐）。

---

## Roadmap

- [ ] 项目卡片数据改为后端维护，支持后台增删改
- [ ] 服务监控增加 CPU / 内存指标（Actuator + Prometheus）
- [ ] 服务详情抽屉：实例元数据、上下线时间
- [ ] 构建状态与最近一次部署信息

---

## License

本项目仅用于学习与个人展示，可自由参考与二次开发。
