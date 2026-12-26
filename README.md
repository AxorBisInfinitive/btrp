# BingTranslatorReverseProxy (BTRP)

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)
![Java 25](https://img.shields.io/badge/Java-25-orange?logo=openjdk&logoColor=white)
![Maven](https://img.shields.io/badge/Maven-C71A36?logo=apachemaven&logoColor=white)

BTRP 是一个在本机运行的 Java 反向代理服务器，将 Bing 网页翻译封装为 HTTP JSON 接口。

## 快速开始

需要 JDK 25 和 Maven。

```powershell
mvn clean verify
java -jar target/btrp-0.1.0-SNAPSHOT.jar
```

`mvn clean verify` 会运行测试并生成可执行 JAR。

## 命令行

| 参数          | 行为                              |
| ------------- | --------------------------------- |
| 不传参数      | 监听 `127.0.0.1:8080`             |
| `--port PORT` | 设置监听端口，范围 `1` 至 `65535` |
| `--help`      | 显示帮助并退出                    |
| `--version`   | 显示版本并退出                    |

指定端口、查看帮助或查看版本：

```powershell
java -jar target/btrp-0.1.0-SNAPSHOT.jar --port 8081
java -jar target/btrp-0.1.0-SNAPSHOT.jar --help
java -jar target/btrp-0.1.0-SNAPSHOT.jar --version
```

- 每次启动选择一种参数用法；在前台运行时可按 `Ctrl+C` 停止。
- 退出码 `1`：端口无法绑定或服务启动失败。
- 退出码 `2`：启动参数无效。

## HTTP API

| 方法   | 路径                 | 请求体                | 成功状态         |
| ------ | -------------------- | --------------------- | ---------------- |
| `GET`  | `/health`            | 无                    | `200 OK`         |
| `GET`  | `/translate/options` | 无                    | `200 OK`         |
| `POST` | `/sessions`          | `{}`                  | `201 Created`    |
| `POST` | `/translate`         | 翻译参数              | `200 OK`         |
| `POST` | `/sessions/close`    | `{"sessionId":"..."}` | `204 No Content` |

请求与响应约定：

- 路径按表中写法精确匹配，不带查询参数。
- POST 请求体是 UTF-8 JSON 对象，使用 `Content-Type: application/json`。
- 只接受接口列出的字段，每个字段只能出现一次。
- JSON 响应的媒体类型为 `application/json; charset=utf-8`。
- 响应带有 `Cache-Control: no-store`。

### 健康检查

`GET /health` 返回 `{"status":"ok"}`，表示本地服务可用。

### 查询翻译选项

`GET /translate/options` 返回随 JAR 发布的语言和语气选项，无需创建会话。

```powershell
$options = Invoke-RestMethod 'http://127.0.0.1:8080/translate/options'
$options.to
```

| 响应字段       | 类型     | 含义                              |
| -------------- | -------- | --------------------------------- |
| `snapshotDate` | 字符串   | 选项快照日期，格式为 `YYYY-MM-DD` |
| `from`         | 选项数组 | 源语言选项，包含 `auto-detect`    |
| `to`           | 选项数组 | 目标语言选项                      |
| `tone.default` | 字符串   | 翻译请求省略 `tone` 时使用的值    |
| `tone.options` | 选项数组 | 语气选项                          |

每个选项包含两个字符串：`value` 用于提交翻译，区分大小写；`label` 用于显示。
目录适合填充下拉列表；具体语言组合和语气的支持情况以上游响应为准。

### 创建会话

向 `POST /sessions` 提交空对象 `{}`。响应示例：

```json
{
  "sessionId": "kskblzdjdwqzkbl6767676",
  "expiresInSeconds": 3599
}
```

| 字段               | 类型   | 含义               |
| ------------------ | ------ | ------------------ |
| `sessionId`        | 字符串 | 本地会话标识       |
| `expiresInSeconds` | 整数   | 会话的本地剩余秒数 |

- `sessionId` 由 22 个无填充 Base64URL 字符组成，区分大小写。
- 剩余秒数按上游页面声明的有效期计算，向下取整。
- 同一个会话可以顺序处理多条翻译，有效期保持不变。
- 会话按进程保存，服务重启后请创建新会话。

### 提交翻译

`POST /translate` 的请求字段均为字符串：

| 字段        | 必填 | 含义                       |
| ----------- | ---- | -------------------------- |
| `sessionId` | 是   | 创建会话返回的有效 ID      |
| `from`      | 是   | 源语言代码，如 `en`        |
| `to`        | 是   | 目标语言代码，如 `zh-Hans` |
| `text`      | 是   | 原文                       |
| `tone`      | 否   | 翻译语气，默认 `Casual`    |

字段约束：

- `from` 和 `to` 须非空，最多 64 个 UTF-16 代码单元。
  首尾不可有空白，且不含控制字符。源语言可填 `auto-detect`。
- `text` 至少包含一个非空白字符。原有空白、换行和 Unicode 字符会保留。
- 显式传入的 `tone` 须非空，最多 64 个 UTF-16 代码单元。
  `Standard` 会在发往上游的请求中省略；其他显式值原样转发。
  客户端省略 `tone` 时，BTRP 使用默认值 `Casual`。

成功响应示例：

```json
{
  "text": "你好，世界！",
  "from": "en",
  "to": "zh-Hans"
}
```

`text` 是译文；`from` 和 `to` 保留请求中的语言代码。

### 关闭会话

向 `POST /sessions/close` 提交只含 `sessionId` 的 JSON 对象。
关闭后，会话停止接收新翻译，已提交的翻译可以完成。

响应为 `204 No Content`，无响应体。
格式正确的 ID 即使已关闭、已过期或未知，也返回 `204`。

### 错误响应

应用错误采用统一的 JSON 格式。程序可按 `error.code` 分支，`error.message` 供人阅读。

```json
{
  "error": {
    "code": "SESSION_NOT_FOUND",
    "message": "Session is not available"
  }
}
```

| HTTP 状态 | `error.code`             | 含义                       |
| --------- | ------------------------ | -------------------------- |
| `400`     | `INVALID_REQUEST`        | 请求格式或内容无效         |
| `403`     | `UPSTREAM_FORBIDDEN`     | 上游拒绝请求               |
| `404`     | `NOT_FOUND`              | 路径不存在                 |
| `404`     | `SESSION_NOT_FOUND`      | 会话未知、已过期或已关闭   |
| `405`     | `METHOD_NOT_ALLOWED`     | 请求方法与路径不匹配       |
| `413`     | `PAYLOAD_TOO_LARGE`      | 请求体超过 1 MiB           |
| `415`     | `UNSUPPORTED_MEDIA_TYPE` | 媒体类型或字符集不受支持   |
| `429`     | `UPSTREAM_RATE_LIMITED`  | 上游限流                   |
| `500`     | `INTERNAL_ERROR`         | 本地服务发生意外错误       |
| `502`     | `UPSTREAM_ERROR`         | 上游通信、状态或响应异常   |
| `503`     | `SERVER_BUSY`            | 本地容量不足或等待提交超时 |
| `504`     | `UPSTREAM_TIMEOUT`       | 上游操作超时               |

- `400` 涵盖请求目标、查询参数、JSON 格式、编码和字段校验。
- `405` 的 `Allow` 响应头列出该路径支持的方法。
- `502` 也包括页面参数缺失、翻译响应无效或上游状态超出预期。
- `503` 包括会话表已满、并发名额用尽或等待会话提交超时。
- 上游提供有效的 `Retry-After` 时，错误响应会转发该响应头。

### 默认资源限制

| 项目                               |    上限 |
| ---------------------------------- | ------: |
| JSON 请求体                        |   1 MiB |
| 会话表                             |      16 |
| 同时处理的创建与翻译任务           | 共 2 项 |
| 单个会话同时提交的上游翻译         |    1 项 |
| 上游连接超时                       |   10 秒 |
| 单次上游操作超时                   |   20 秒 |
| 单次创建或翻译任务总时限（含等待） |   40 秒 |

## 翻译示例

下面的 PowerShell 示例创建会话、将英文翻译成简体中文，并在用完后关闭会话。

```powershell
$base = 'http://127.0.0.1:8080'
$type = 'application/json; charset=utf-8'
$session = Invoke-RestMethod "$base/sessions" `
    -Method Post -ContentType $type -Body '{}'
try {
    $body = @{
        sessionId = $session.sessionId
        from = 'en'
        to = 'zh-Hans'
        text = 'Hello, world!'
    } | ConvertTo-Json -Compress
    Invoke-RestMethod "$base/translate" -Method Post -ContentType $type `
        -Body ([Text.Encoding]::UTF8.GetBytes($body))
} finally {
    $close = @{ sessionId = $session.sessionId } | ConvertTo-Json -Compress
    Invoke-RestMethod "$base/sessions/close" `
        -Method Post -ContentType $type -Body $close
}
```
