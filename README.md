# boot3-01-crud

Spring Boot 3 + MyBatis-Plus 的课程管理 CRUD 练习项目，W1 阶段产出。

## 技术栈

- Java 21
- Spring Boot 3.5.0
- MyBatis-Plus 3.5.17
- MySQL 8.x
- Maven 3.8.8

## 环境要求

- JDK 21（`java -version` 确认）
- Maven 3.8+
- MySQL 8.x，本地 3306 端口

## 启动步骤

1. 建库建表

   ```bash
   mysql -u root -p < docs/schema.sql
   ```

   或在 Navicat 里打开 `docs/schema.sql` 全选执行。**只对全新库执行一次**，重复执行会插入重复种子数据。

2. 改数据库密码

   `boot3-01-crud/src/main/resources/application.yml`：

   ```yaml
   spring:
     datasource:
       username: root
       password: 你的密码
   ```

3. 启动

   ```bash
   cd boot3-01-crud
   mvn spring-boot:run
   ```

   或 IDEA 里运行 `Boot301CrudApplication`。

4. 验证

   ```bash
   curl "http://localhost:8081/api/courses?page=1&size=5"
   ```

   返回 `code: 0` 即启动成功。

## 表结构

### t_category 分类表

| 字段 | 类型 | 说明 |
|---|---|---|
| id | BIGINT | 主键，自增 |
| name | VARCHAR(64) | 分类名 |
| sort | INT | 排序值，升序 |
| created_at | DATETIME | 创建时间 |
| updated_at | DATETIME | 更新时间 |
| deleted | TINYINT | 逻辑删除，0 正常、1 已删 |

### t_course 课程表

| 字段 | 类型 | 说明 |
|---|---|---|
| id | BIGINT | 主键，自增 |
| category_id | BIGINT | 所属分类 id |
| title | VARCHAR(128) | 课程标题 |
| cover_url | VARCHAR(512) | 封面图，可空 |
| price | DECIMAL(10,2) | 价格 |
| status | TINYINT | 0 草稿、1 上架、2 下架 |
| created_at | DATETIME | 创建时间 |
| updated_at | DATETIME | 更新时间 |
| deleted | TINYINT | 逻辑删除 |

### t_lesson 章节表

| 字段 | 类型 | 说明 |
|---|---|---|
| id | BIGINT | 主键，自增 |
| course_id | BIGINT | 所属课程 id |
| title | VARCHAR(128) | 章节标题 |
| sort | INT | 章节顺序 |
| duration_sec | INT | 时长，秒 |
| created_at | DATETIME | 创建时间 |
| updated_at | DATETIME | 更新时间 |
| deleted | TINYINT | 逻辑删除 |

## 接口清单

| 方法 | 路径 | 入参 | 返回 | 说明 |
|---|---|---|---|---|
| POST | /api/courses | body：categoryId、title、price、status | 新课程 id | 新增课程 |
| GET | /api/courses/{id} | path：id | Course 实体 | 课程详情 |
| PUT | /api/courses/{id} | body 同新增 | null | 更新课程 |
| DELETE | /api/courses/{id} | path：id | null | 逻辑删除 |
| GET | /api/courses | page、size、status、keyword、sortBy、dir | `PageResult<Course>` | 分页查询 |
| GET | /api/courses/{id}/detail | path：id | CourseDetailVO | 详情 + 分类名 + 章节列表 |
| GET | /api/courses/{id}/detail-join | path：id | CourseDetailVO | 同 detail，一条 JOIN 实现（对照用） |
| GET | /api/categories | 无 | `List<Category>` | 分类列表 |

**分页参数说明**

- `page`：页码，默认 1，小于 1 按 1 处理
- `size`：每页条数，默认 10，最大 50
- `status`：可选，按状态过滤
- `keyword`：可选，按标题模糊匹配
- `sortBy`：`price`、`id`，默认 `created_at`
- `dir`：`asc` / `desc`，默认 `desc`

## 缓存设计

### 缓存了什么

| 目标 | Redis key | TTL | 实现方式 |
|---|---|---|---|
| 课程详情 | `course:detail::{id}` | 600 s | `@Cacheable` |
| 课程列表 | `course:page:{page}:{size}:{status}:{keyword}:{sortBy}:{dir}` | 300 s + 0~59 s 随机 | 手写 Cache-Aside |
| 课时列表 | 不缓存 | — | — |

列表 key 的空值位统一用 `-` 占位（`status=-`、`keyword=-`），`sortBy`、`dir` 为空时补默认值 `created_at`、`desc`，保证同一次查询每次都落到同一个 key 上，不会在缓存里出现两份。列表查出来是空结果时 TTL 降到 60 s，防止空结果长期占位。

### 写操作怎么失效

单条详情走注解，update 和 delete 各挂一个：

```java
@CacheEvict(cacheNames = "course:detail", key = "#id")
```

列表缓存走手写。`evictPageCache()` 用 SCAN 扫出 `course:page:*`，收集完一次性 `UNLINK`：

```java
try (Cursor<String> cursor = redisTemplate.scan(
        ScanOptions.scanOptions().match(PAGE_KEY_PREFIX + "*").count(200).build())) {
    cursor.forEachRemaining(keys::add);
    if (!keys.isEmpty()) {
        redisTemplate.unlink(keys);
    }
}
```

create、update、delete 三个方法写完库各调一次。用 `UNLINK` 而不是 `DEL`，是把释放内存的动作交给后台线程，不在请求线程上阻塞。

### 三条判断

**一、列表缓存为什么不用 `@CacheEvict`**

因为 key 不可枚举。列表 key 由六个参数拼成，一次写操作要让所有组合失效，而 `update(id, dto)` 的入参里只有 id 和 dto，拿不到缓存里当前存在哪些组合。

再往上，`Cache` 接口在删除上只提供了 `evict(key)` 和 `clear()`，没有按前缀删除。原因是它要同时兼容本地缓存实现——哈希表没有「前缀」这个概念，只有 Redis 才有 SCAN。接口取的是能力交集，所以按模式删除只能自己写。

**二、课时列表为什么不缓存**

不是不能，是不值得。课时是按 `course_id` 走的单表索引查询，回源本身就是一条走索引的简单查询，加缓存的收益低于多一份缓存带来的不一致窗口和维护成本。缓存应该加在「回源贵」或者「查询重」的地方，不是加在所有查询上。

**三、详情为什么缓存 VO，不缓存 Entity**

`detail(Long id)` 是 update 和 delete 的前置读——先查出当前记录，改完再写回。如果给它加缓存，回源可能拿到一条旧记录，再写回库就把别人在这期间改的内容覆盖掉了。所以 Entity 层一律直查库，缓存在展示层的 `CourseDetailVO` 上：VO 是展示用的聚合结果，允许在失效窗口内短暂陈旧；Entity 是事实本身，一旦陈旧，脏会顺着依赖扩散。

### 击穿防护的实测

在实验接口 `/api/cache/hot`（无锁）与 `/api/cache/hot-safe`（锁 + 双检）上做了对照：两者都模拟 200 ms 的回源耗时，TTL 30 s，压测前手工 `DEL` 掉 key，50 并发打同一个 id。

```
无锁   50 个请求全部回源，总耗时 234 ms
有锁   1 个请求回源，49 个等待后读缓存，总耗时 298 ms
```

数据库压力降到 1/50，响应时间只增加 27%（64 ms）。关键点是这 64 ms 说明它不是串行化——真串行应该是 50 × 200 ms = 10 s，49 个线程是并行在等锁。

代价也要说清楚：这把同一个 key 的并发度从 50 压到了 1，所以只在热点 key 上值得这么做。目前这层防护只落在实验接口，业务详情接口仍是「过期瞬间全部回源」。

## 错误码

| code | 含义 | 出现场景 |
|---|---|---|
| 40001 | 参数校验失败 | `@Valid` 不通过、路径参数类型错误 |
| 40101 | 未登录 | 预留，当前无鉴权 |
| 40301 | 无权限 | 预留 |
| 40401 | 资源不存在 | id 查不到、已逻辑删除 |
| 40901 | 重复提交 | 预留 |
| 50001 | 业务处理失败 | `BusinessException` |
| 50000 | 系统繁忙 | 未捕获异常，看服务端日志 |

## 目录结构

```text
spring-boot3/
├── README.md
├── docs/
│   ├── schema.sql
│   └── postman/
├── pom.xml
└── boot3-01-crud/
    └── src/main/java/com/czc/crud/
        ├── common/      Result、ErrorCode、异常处理
        ├── config/      MyBatis-Plus 配置、自动填充
        ├── controller/  CourseController、CategoryController、HelloController
        ├── dto/         CourseCreateDTO
        ├── entity/      Course、Category、Lesson
        ├── mapper/      CourseMapper、CategoryMapper、LessonMapper
        ├── service/     CourseService、CategoryService
        └── vo/          CourseDetailVO、LessonVO
```

## 已知限制

- 无鉴权，所有接口公开
- 分类和章节只有查询，没有增删改
- 分页只支持单表，多表 JOIN 分页未做
