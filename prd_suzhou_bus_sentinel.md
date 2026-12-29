# 苏州公交「盯车哨兵」Android 版 — 完整 PRD 与实施规格书（Agent-Ready v1.0）

> **文档用途**：本文件为**完全自包含的产品需求与工程规格说明书（Single Source of Truth）**，可直接交付给其他电脑上的开发者或 AI 编程智能体，无需依赖外部仓库或额外口头澄清，即可端到端完成开发、单元测试与 APK 打包。
> **应用名称**：苏州盯车哨兵（`SuzhouBusSentinel`）
> **应用包名**：`com.suzhou.bussentinel`
> **目标平台**：纯 Android（MinSDK 29 / Android 10，TargetSDK 35 / Android 15）
> **架构模式**：100% 纯本地运行（零后端、零登录、APK 直接分发给个人与同事使用）

---

## 1. 产品概述与 MVP 边界

### 1.1 背景与核心痛点
日常在苏州乘坐公交上下班时，传统查车工具（微信“苏州智慧公交”小程序、高德/车来了）存在四大痛点：
1. **出门时机焦虑**：在家洗漱或准备下班时，需要知道“扣除我走到车站的耗时，还有几分钟必须出门”，而非孤立的到站时间。
2. **高频切 App 打扰**：等车时需要每 1~2 分钟看一眼进度，频繁解锁 → 找 App/小程序 → 定位 → 刷新非常繁琐。
3. **每天手动开启反人性**：通勤高度规律，但人容易忘记手动开提醒，需要按时间段自动唤醒、到点自动收起。
4. **单班车信息盲区**：当最近一班车已赶不上时，急需立刻看到**下一班车**的预计到站时间或起点站待发时间。

### 1.2 产品定位
一款极简、无感、零后端的 **Android 通勤盯车哨兵**：平时 0 后台休眠省电；到达订阅时间窗自动唤醒，在 **顶部悬浮微胶囊（自制安卓灵动岛）**、**桌面小组件**、**锁屏/通知栏实时卡片** 三端同步展示实时到站倒计时；快到出门点时触发一次性强提醒，点击“已上车”或到结束时间自动退场。

### 1.3 MVP 范围边界

| 类别 | MVP v1.0 必须实现（In Scope） | 明确不做（Out of Scope） |
| :--- | :--- | :--- |
| **平台与分发** | 纯 Android 原生 Kotlin APK，直接安装分发 | iOS、后端服务器、账号体系、应用商店上架 |
| **订阅粒度** | 支持创建多条订阅（如早/晚高峰），**每条订阅绑定 1 个固定站点 + 1 条线路的指定方向** | 单条订阅聚合多条备选线路、换乘路线规划 |
| **触达形态** | **顶部悬浮微胶囊** + **4×2 桌面小组件** + **锁屏/通知栏常驻实时卡片** + **一次性强提醒通知** | 厂商私有商业实况窗 SDK |
| **自动化** | 精确闹钟按时间段自动启停、内置中国法定节假日跳过（含调休）、手动“临时盯车”与“今日关闭” | 地理围栏判上车、到站下车提醒 |
| **辅助能力** | 按站名搜索站点并预览线路防选错方向、国产机防杀后台权限体检页 | 实时地图轨迹、线路公告、多语言国际化 |

---

## 2. 推荐技术栈与工程目录结构

### 2.1 技术栈锁定
* **语言**：Kotlin 2.0+（Coroutines + Flow）
* **UI 框架**：Jetpack Compose + Material 3（主界面）
* **桌面小组件**：Jetpack Glance (`androidx.glance:glance-appwidget`)
* **顶部悬浮微胶囊**：Android 原生 `WindowManager` + 轻量 XML/自定义 View + `ValueAnimator`（避免在 Service Overlay 中强行挂载 Compose 导致 `LifecycleOwner`/`Recomposer` 崩溃与高内存占用）
* **本地存储**：Room (KSP) + Jetpack DataStore (Preferences)
* **网络与序列化**：OkHttp 4.x + `kotlinx-serialization-json`
* **定时与后台**：`AlarmManager` (`setExactAndAllowWhileIdle`) + `ForegroundService`
* **构建工具**：Gradle Kotlin DSL (`build.gradle.kts`)，启用 R8 压缩（目标 Release APK < 10 MB）

### 2.2 推荐包目录结构
```text
app/src/main/
├── AndroidManifest.xml
├── assets/
│   └── cn_holidays_2026_2027.json          # 纯本地法定节假日与调休补班日期表
├── res/
│   └── layout/
│       ├── overlay_pill_compact.xml        # 顶部悬浮胶囊（紧凑态）
│       └── overlay_pill_expanded.xml       # 顶部悬浮胶囊（展开卡片态）
└── java/com/suzhou/bussentinel/
    ├── BusSentinelApp.kt                   # Application：通知渠道初始化、依赖容器
    ├── data/
    │   ├── api/
    │   │   ├── SuzhouBusApiClient.kt       # OkHttp 客户端（含 app.szgjgs.com TLS 适配）
    │   │   ├── SuzhouBusDecryptor.kt       # AES-256-CBC 解密实现
    │   │   └── ApiDtos.kt                  # 接口响应 DTO 与容错解析
    │   └── local/
    │       ├── AppDatabase.kt              # Room 数据库
    │       ├── SubscriptionDao.kt          # 订阅与运行快照 DAO
    │       ├── Entities.kt                 # SubscriptionEntity, RuntimeSnapshotEntity
    │       ├── HolidayCalendar.kt          # 节假日/调休本地判定器
    │       └── UserPrefsStore.kt           # DataStore：胶囊坐标与全局偏好
    ├── domain/
    │   ├── model/
    │   │   └── BusMonitorModels.kt         # 领域模型、车辆状态枚举、出门倒计时计算
    │   └── logic/
    │       ├── BusStateEvaluator.kt        # 接口数据 -> 展示状态 & 出门倒计时纯函数
    │       ├── AlertDeduplicator.kt        # 同一班车防重复轰炸状态判定纯函数
    │       └── NextAlarmCalculator.kt      # 下次精确唤醒时间计算（含周期与节假日）
    ├── scheduler/
    │   ├── AlarmScheduler.kt               # AlarmManager 注册与取消封装
    │   ├── AlarmReceiver.kt                # 处理 START_MONITOR / STOP_MONITOR 闹钟广播
    │   └── BootReceiver.kt                 # 开机/时区变更后重注册闹钟
    ├── service/
    │   ├── BusMonitorService.kt            # 前台轮询服务（协调 API、通知、胶囊、小组件）
    │   └── NotificationHelper.kt           # 常驻实时卡片通知 + 一次性强提醒通知
    ├── overlay/
    │   └── FloatingPillController.kt       # 顶部悬浮微胶囊管理（展开/拖动/吸边/横屏隐身）
    ├── widget/
    │   ├── BusGlanceWidget.kt              # 4×2 桌面小组件 UI（激活态 / 休眠态）
    │   ├── BusWidgetReceiver.kt            # AppWidgetProvider 接收器
    │   └── WidgetActions.kt                # 小组件按钮回调（手动刷新/临时盯车/关闭）
    └── ui/
        ├── MainActivity.kt                 # Compose 导航宿主
        ├── theme/Theme.kt                  # 统一色彩与排版规范
        └── screens/
            ├── HomeScreen.kt               # 首页：订阅列表 + 监控横幅 + 权限体检条
            ├── StationRoutePickerScreen.kt # 搜站与选线向导（实时预览防选错方向）
            ├── SubscriptionEditorScreen.kt # 新建/编辑订阅配置页
            └── PermissionCheckScreen.kt    # 国产机防杀后台权限体检页
```

---

## 3. 苏州公交实时接口完整契约与解密规格（自包含）

> [!IMPORTANT]
> 本节完整提炼自苏州公交微信小程序实时接口，执行智能体可直接按本节实现，**无需访问外部代码仓库**。

### 3.1 基础网络配置与 TLS 避坑
* **Base URL**：`https://app.szgjgs.com:58050`
* **API Path 前缀**：`/smartbus/forservice/mobile/BusService/MiniApps`
* **请求方式**：`HTTP GET`
* **超时设置**：连接超时 `8s`，读取超时 `8s`
* **⚠️ TLS 证书关键避坑**：`app.szgjgs.com:58050` 服务端证书链在部分 Android 设备上可能触发 `SSLHandshakeException`。实现 `OkHttpClient` 时，应**仅针对主机名 `app.szgjgs.com`（端口 `58050`）** 配置兼容的自签名/宽松证书信任策略（`X509TrustManager` + `HostnameVerifier` 校验 `hostname == "app.szgjgs.com"`），不要影响其他域名。

### 3.2 每次请求必须携带的 HTTP Headers
```http
Host: app.szgjgs.com:58050
Connection: keep-alive
nonce: <8位随机字母数字字符串，字符集 a-zA-Z0-9>
timestamp: <当前 Unix 秒级时间戳，如 1735437600>
content-type: application/json
Accept-Encoding: gzip, deflate
User-Agent: Mozilla/5.0 (iPhone; CPU OS 18_7 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.75(0x18004524) NetType/5G Language/zh_CN
```

### 3.3 响应解密算法（精确到字节级）
所有 API 响应 Body 均为 Base64 编码的 AES-CBC 密文。**解密所需的 `iv`、`nonce`、`timestamp` 全部从 HTTP 响应头（Response Headers）获取**（HTTP Header 名称大小写不敏感）：
1. 读取响应头：
   * `ivBase64 = response.header("x-encryption-iv")`
   * `resNonce = response.header("nonce")`
   * `resTimestamp = response.header("timestamp")`
   * 若任一缺失，抛出 `DecryptionHeaderMissingException`。
2. 计算 AES Key：
   * 拼接明文串：`raw = "$resNonce\$$resTimestamp"`（中间有一个美元符号 `$`）
   * 计算标准 32 位小写十六进制 MD5：`md5Hex = md5(raw.toByteArray(Charsets.UTF_8)).lowercase()`
   * 将该 32 字符 ASCII 字符串转为字节数组：`keyBytes = md5Hex.toByteArray(Charsets.UTF_8)`（长度 32 字节 = AES-256）
3. 解码 IV 与密文：
   * `ivBytes = Base64.decode(ivBase64)`（长度 16 字节）
   * `cipherBytes = Base64.decode(responseBodyText.trim())`
4. AES 解密：
   * 算法：`Cipher.getInstance("AES/CBC/PKCS5Padding")`
   * 解密得到 UTF-8 明文 JSON 字符串并反序列化。

**Kotlin 参考实现片段（可直接采用）**：
```kotlin
object SuzhouBusDecryptor {
    fun decrypt(
        bodyBase64: String,
        ivBase64: String,
        nonce: String,
        timestamp: String,
    ): String {
        val md5Hex = MessageDigest.getInstance("MD5")
            .digest("$nonce\$$timestamp".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val keySpec = SecretKeySpec(md5Hex.toByteArray(Charsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec(Base64.decode(ivBase64.trim(), Base64.DEFAULT))
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
        val decryptedBytes = cipher.doFinal(Base64.decode(bodyBase64.trim(), Base64.DEFAULT))
        return String(decryptedBytes, Charsets.UTF_8)
    }
}
```

### 3.4 MVP 所需接口详情

#### 接口 1：按站名搜索站点（仅添加订阅时调用）
* **Endpoint**：`GET /Query_ByStationName`
* **Query 参数**：`stationName=<URL编码的站名关键词>`
* **解密后 JSON 结构**：
```json
{
  "status": true,
  "msg": "success",
  "items": [
    {
      "stationId": "100234",
      "stationName": "星海广场",
      "latitude": 31.318245,
      "longitude": 120.671982,
      "stationRoad": "星海街西侧",
      "stationDirect": "往南"
    }
  ]
}
```
* **容错说明**：`latitude`/`longitude` 可能返回数字或字符串；`stationRoad`/`stationDirect`/`roadName`/`direction` 可能为空，界面展示副标题时按 `stationRoad ?: roadName` 与 `stationDirect ?: direction` 优雅拼接。
* **摆脱实时 GPS 定位的关键设计**：选中站点时，**将接口返回的 `latitude` 和 `longitude` 一并存入本地订阅表**，后续后台轮询接口 2 时直接传站点的经纬度，无需任何定位权限！

#### 接口 2：查询指定站点的实时到站预测（选线预览 & 后台轮询使用）
* **Endpoint**：`GET /Query_ByStationID`
* **Query 参数**：
  * `stationId`: 站点 ID（必填）
  * `requestId`: `<当前毫秒时间戳><6位随机数字>`（必填）
  * `longitude`: 订阅保存的站点经度（可选，有则传）
  * `latitude`: 订阅保存的站点纬度（可选，有则传）
  * `segmentId`: 线路方向段 ID（后台轮询单线路时建议传入；选线预览时不传以获取经过该站的所有线路）
* **解密后 JSON 结构**：
```json
{
  "status": true,
  "msg": "success",
  "items": [
    {
      "routeId": "2001",
      "routeName": "2路",
      "segmentId": "2001_0",
      "startStation": "园区行政中心",
      "endStation": "灵岩山首末站",
      "startTime": "05:30",
      "endTime": "22:30",
      "nearbyForecastStation": 3,
      "nearbyForecastDistance": 1240,
      "predictArriveTime": 6,
      "nearbyForecastStation2": 7,
      "nearbyForecastDistance2": 3100,
      "predictArriveTime2": 14,
      "leaveTime": "08:15"
    }
  ]
}
```
* **容错说明**：
  * 所有整型字段（`nearbyForecastStation`, `nearbyForecastDistance`, `predictArriveTime` 及其 `2` 后缀）在服务端 JSON 中可能以 `Int`、`Double`、`String` 或 `null` 出现，必须写宽容反序列化器统一转为 `Int?`。
  * 后台轮询匹配目标线路时，优先按 `segmentId` 精确匹配；若 `segmentId` 为空则按 `routeId` 匹配。

---

## 4. 功能需求详述（Functional Requirements）

### FR-01：通勤订阅规则管理
用户可以创建、编辑、开关、删除多条订阅规则，并在任意时刻点击某条订阅上的「立即临时盯车」手动启动一次 30 分钟的监控。

| 字段 | 校验规则 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `name` | 非空，1~16 字符 | `早高峰上班` | 展示在卡片与通知标题中 |
| `stationId` / `stationName` | 必选 | 无 | 固定上车站点 |
| `stationRoadHint` | 可空 | `""` | 如 `星海街西侧 · 往南`，辅助辨认 |
| `stationLat` / `stationLng` | Double? | 站点自带 | 轮询传参用，避免请求 GPS |
| `routeId` / `routeName` / `segmentId` | 必选 | 无 | 绑定的 1 条线路及唯一方向 |
| `endStation` | 可空 | 接口返回 | 终点站名称，展示为 `往 XXX` |
| `startTimeMinute` / `endTimeMinute` | `0..1439`（自 00:00 起的分钟数）；要求 `end > start` 且 `end - start <= 180`（最长 3 小时防耗电） | `07:50` ~ `08:30` | 自动盯车时间窗（MVP 不支持跨 00:00 午夜时段，校验提示用户） |
| `repeatDaysBitmask` | 7 位掩码（bit0=周一 .. bit6=周日），至少选 1 天 | `0b0011111`（周一至周五） | 快捷按钮：工作日 / 每天 / 自定义 |
| `skipCnHolidays` | Boolean | `true` | 跳过本地表中的中国法定放假日，且调休补班日自动视为工作日 |
| `walkMinutes` | `0..30` | `5` | 步行到站分钟数；`0` 表示不计算出门倒计时 |
| `alertType` | `BY_MINUTES` / `BY_STATIONS` / `OFF` | `BY_MINUTES` | 一次性强提醒触发条件 |
| `alertThreshold` | 分钟 `1..30` 或 站数 `1..10` | `8`（分钟）或 `3`（站） | 命中即震动/响铃提醒一次 |
| `enableFloatingPill` | Boolean | `true` | 监控期间自动弹出顶部悬浮微胶囊 |
| `isEnabled` | Boolean | `true` | 是否参与定时闹钟调度 |

* **时间窗防重叠校验**：保存或开启订阅时，若与另一条已启用订阅存在**共同星期且时间窗重叠**，阻止保存并提示：“与「XXX」的时间段重叠，请调整时间或关闭其中一条”。

---

### FR-02：车辆状态解析与“出门倒计时”算法（`BusStateEvaluator`）

每次轮询拿到目标线路数据后，按以下精确规则计算展示模型：

#### 1. 单班车状态判定（班次 1 与班次 2 通用）
| 优先级 | 条件 | 状态枚举 (`BusArrivalStatus`) | 文案格式化规则 |
| :--- | :--- | :--- | :--- |
| 1 | `station == null` | `NO_DATA` | `暂无车辆信息` |
| 2 | `station == -1` 且 当前时间 < `route.startTime` | `NOT_STARTED` | `未运营 · 首班 ${route.startTime}` |
| 3 | `station == -1` 且 当前时间 > `route.endTime` | `ENDED` | `今日已停运` |
| 4 | `station == -1`（运营时段内） | `WAITING_DEPARTURE` | 若 `leaveTime` 非空：`待发 · ${leaveTime}发车`；否则 `等待发车` |
| 5 | `station == 0 && (distance ?: 0) == 0 && (minutes ?: 0) == 0` | `AT_STATION` | `已进站` |
| 6 | `station == 0` | `ARRIVING_SOON` | `即将进站` |
| 7 | `station > 0` | `APPROACHING` | 时间：`minutes > 0 ? "${minutes}分" : "1分内"`；距离：`distance > 0 ? "%.1fkm".format(distance/1000.0) : "100m内"` |

#### 2. 出门倒计时与“自动聚焦下一班车”规则
设用户配置步行时间为 $W = \text{walkMinutes}$：
* 若 $W = 0$：不计算出门建议，胶囊主展示始终为第 1 班车。
* 若 $W > 0$ 且第 1 班车处于 `APPROACHING` / `ARRIVING_SOON` / `AT_STATION`（记其预计分钟数为 $T_1$，`ARRIVING_SOON`/`AT_STATION` 视作 $T_1 = 0$）：
  * 计算 $L_1 = T_1 - W$：
  * **$L_1 > 2$**：正常逼近态；提示 `还有 ${L_1} 分出门`。
  * **$0 \le L_1 \le 2$**：**紧急出门态（橙红高亮）**；提示 `现在出门!`（若 $L_1 > 0$ 可显示 `还有 ${L_1} 分出门!`）。
  * **$L_1 < 0$（第 1 班车大概率赶不上）**：
    * 第 1 班车在展开详情/小组件中弱化置灰并标注 `(可能赶不上)`。
    * 若第 2 班车处于 `APPROACHING`（预计分钟数 $T_2$），计算 $L_2 = T_2 - W$：
      * **顶部紧凑胶囊自动切换高亮第 2 班车**：如 `2路 · 下班${T_2}分`（若 $0 \le L_2 \le 2$ 则同样进入紧急出门态！）。
    * 若无第 2 班车但有 `leaveTime`，胶囊副提示显示 `待发 ${leaveTime}`。

---

### FR-03：纯本地定时调度、前台轮询与防轰炸强提醒

#### 1. 定时调度器（`AlarmScheduler` & `NextAlarmCalculator`）
* 使用 `AlarmManager.setExactAndAllowWhileIdle(RTC_WAKEUP, triggerAtMillis, pendingIntent)` 分别注册：
  * `ACTION_START_MONITOR`（带 `subscriptionId`）
  * `ACTION_STOP_MONITOR`（带 `subscriptionId`，在监控启动时注册，兜底确保必停）
* **下一次启动时间计算规则**：
  * 从今天开始向后扫描最多 14 天，找到第一个满足“日期匹配”且“触发时间戳 > 当前时间”的 `startTime`。
  * **日期匹配逻辑**（`HolidayCalendar`）：
    * 若 `skipCnHolidays == false`：仅判断当天星期是否在 `repeatDaysBitmask` 内。
    * 若 `skipCnHolidays == true`：
      1. 若当天在 `holidays` 集合中 → **跳过**（放假不闹）。
      2. 若当天在 `workdays`（调休补班周末）集合中，且 `repeatDaysBitmask` 包含全部工作日（周一~周五）→ **视为工作日生效**！
      3. 否则按 `repeatDaysBitmask` 正常判断。
* **系统重启恢复**：`BootReceiver` 监听 `ACTION_BOOT_COMPLETED`、`ACTION_TIME_CHANGED`、`ACTION_TIMEZONE_CHANGED`，重新扫描数据库注册所有已启用订阅的闹钟。

#### 2. 前台轮询服务（`BusMonitorService`）
* **启动入口**：
  1. 定时闹钟触发 `ACTION_START_MONITOR`（持续至 `endTime`）。
  2. 用户点击「立即临时盯车」（默认持续 **30 分钟**，不修改原订阅配置）。
* **动态轮询间隔（省电策略）**：
  * 亮屏（`PowerManager.isInteractive == true`）或 车辆距离 ≤ 3 站：**每 15 秒**轮询一次。
  * 息屏且车辆距离 > 3 站（或待发车）：**每 30 秒**轮询一次。
  * 连续网络失败 ≥ 3 次：指数退避至 **30 秒**重试，并标记 `isStale = true`（保留最后一次成功快照显示，绝不清空画面）。
* **每次轮询成功后，并行驱动四个输出面**：
  1. 写入 `monitor_runtime_state` 表；
  2. 更新常驻前台通知（静默）；
  3. 刷新顶部悬浮微胶囊（若开启且有权限）；
  4. 调用 `BusGlanceWidget().updateAll(context)` 主动刷新桌面小组件；
  5. 运行 `AlertDeduplicator` 判断是否弹出一次性强提醒通知。

#### 3. 同一班车防重复轰炸去重算法（`AlertDeduplicator`）
由于 `/Query_ByStationID` 不返回车牌号 `busNo`，必须通过状态机防止每 15 秒重复响铃：
* **输入**：当前订阅提醒配置（`alertType`, `alertThreshold`, `walkMinutes`）、当前第 1 班车数据 `(minutes, stations, status)`、历史去重状态 `(alertedForCurrentBus, lastAlertedMinutes, lastAlertedStations)`。
* **命中判定（`isHit`）**：
  * `alertType == BY_MINUTES`：`status` 为运行/进站态 且 `effectiveMinutes <= alertThreshold`（注：`AT_STATION`/`ARRIVING_SOON` 时 `effectiveMinutes = 0`）。
  * `alertType == BY_STATIONS`：`status` 为运行/进站态 且 `stations <= alertThreshold`。
  * `alertType == OFF`：恒为 `false`。
* **触发与重置规则**：
  * 若 `alertedForCurrentBus == false` 且 `isHit == true`：
    * **触发一次性强提醒！**
    * 置 `alertedForCurrentBus = true`，记录 `lastAlertedMinutes = effectiveMinutes`，`lastAlertedStations = stations`。
  * 若 `alertedForCurrentBus == true`：
    * 检测到**下一班车接替**（以下任一成立即重置 `alertedForCurrentBus = false`）：
      1. `effectiveMinutes >= lastAlertedMinutes + 4`（预计分钟数显著回跳）
      2. `stations >= lastAlertedStations + 2`（剩余站数显著回跳）
      3. `status` 变为 `WAITING_DEPARTURE` / `NO_DATA`
    * 否则即使仍满足 `isHit`，**绝对不再响铃**（仅更新 `lastAlertedMinutes = min(lastAlertedMinutes, effectiveMinutes)` 追踪该车继续逼近）。

---

### FR-04：顶部悬浮微胶囊（“自制安卓灵动岛”）

由 `FloatingPillController` 在 `BusMonitorService` 内控制生命周期，使用 `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY`。

#### 1. 窗口配置与避坑
* Flags：`FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN`（紧凑态不抢焦点、不拦输入法；展开态增加 `FLAG_WATCH_OUTSIDE_TOUCH` 以便点击外部空白自动收起）。
* 默认位置：顶部水平居中，Y 轴起始位置位于状态栏下方安全区（`statusBarHeight + 6dp`），避开绝大多数居中挖孔摄像头。

#### 2. 四种视觉状态
* **状态 1（正常逼近态）**：深黑胶囊（`#EE111827` + 1dp `#33FFFFFF` 描边），左蓝点 `#3B82F6` + 线路名 + `6分·3站`。
* **状态 2（紧急出门态，`0 <= leaveIn <= 2`）**：深黑底 + 橙红呼吸描边 `#EF4444` + 火焰/行人图标 + `2路 · 立即出门!`。
* **状态 3（已进站/即将进站态）**：深黑底 + 翡翠绿点 `#10B981` + `2路 · 即将进站`。
* **状态 4（待发/异常/休眠态）**：深灰底 `#EE374151` + `2路 · 待发 08:15` 或 `2路 · 重试中`。

#### 3. 完整手势交互
| 手势 | 行为 |
| :--- | :--- |
| **单击紧凑胶囊** | 切换为展开卡片态（展示两班车、出门倒计时、刷新与关闭按钮）；8 秒无操作或点击外部空白自动收起回紧凑态 |
| **长按并拖动（位移 > 8dp）** | 自由拖动胶囊位置；松手后自动限制在顶部安全区域内（Y 轴限制在屏幕顶部 25% 范围内，避免挡住屏幕中央），并将 `(xRatio, yOffsetDp)` 持久化到 DataStore |
| **紧凑态向上快速滑动** | 临时隐藏胶囊 **10 分钟**（不停止后台监控，常驻通知栏保留 `[显示胶囊]` 按钮可随时手动召回） |
| **屏幕旋转至横屏** | `Configuration.ORIENTATION_LANDSCAPE` 时自动 `View.GONE` 隐藏（防止看视频/玩游戏挡屏），切回竖屏自动恢复 |
| **未授予悬浮窗权限** | 不弹窗崩溃，静默跳过胶囊显示，由通知栏卡片与桌面小组件继续工作 |

---

### FR-05：桌面小组件（4×2 Jetpack Glance Widget）
* **监控激活态**：显示绿点“盯车中”、线路与站点、醒目的第一班车分钟/站数/距离、出门倒计时高亮胶囊、第二班车时间、上次刷新时间，右上角带 `[刷新]` 与 `[关闭今日监控]` 按钮。
* **非监控休眠态**：显示灰点“休眠中”、线路与站点、`下次盯车：明天 07:50`（实时通过 `NextAlarmCalculator` 计算）、右上角 `[刷新]`（点击发起单次即时查询并短暂更新数据）和右下角 `[▶ 立即临时盯车]`（一键拉起 30 分钟前台盯车与顶部胶囊）。
* **若尚未创建任何订阅**：显示空状态引导卡片“点击配置你的第一条通勤公交订阅”，点击打开 App 首页。

---

### FR-06：锁屏/通知栏常驻卡片、强提醒通知 & 国产 ROM 权限体检
* **两个独立通知渠道（`NotificationChannel`）**：
  1. `channel_monitor_ongoing`（重要性：`IMPORTANCE_LOW` / 无声无震动 / 锁屏公开显示 `VISIBILITY_PUBLIC`）：承载 `ForegroundService` 常驻实时卡片，包含 3 个 Action 按钮：**`立即刷新`**、**`显示胶囊`**（胶囊被临时隐藏时点击召回）、**`已上车(关)`**。
  2. `channel_bus_alert`（重要性：`IMPORTANCE_HIGH` / 开启默认提示音与震动 / 锁屏弹窗）：承载一次性强提醒通知，点击打开 App，通知上附带 **`已上车(停)`** 快捷按钮。
* **防杀后台权限体检页**：实时检测 4 项系统权限状态（绿勾/去开启）：
  1. 通知权限（Android 13+ `POST_NOTIFICATIONS`）
  2. 精确闹钟权限（Android 12+ `AlarmManager.canScheduleExactAlarms()` → 跳转 `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`）
  3. 忽略电池优化（`PowerManager.isIgnoringBatteryOptimizations()` → 跳转 `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`）
  4. 悬浮窗权限（`Settings.canDrawOverlays()` → 跳转 `ACTION_MANAGE_OVERLAY_PERMISSION`）
  5. 底部附国产 ROM（小米/华为/OPPO/vivo/荣耀）自启动与后台弹出界面设置引导，提供一键跳转本应用系统详情页（`ACTION_APPLICATION_DETAILS_SETTINGS`）。

---

## 5. 界面交互线框图与视觉规范

### 5.1 色彩与排版规范
* **主背景（App 内）**：Material 3 动态/浅色浅灰底 `#F8FAFC`（支持深色模式 `#0F172A`）
* **语义强调色**：
  * 科技蓝（正常行驶 / 主按钮）：`#2563EB`
  * 翡翠绿（即将进站 / 监控运行中）：`#10B981`
  * 警示橙红（紧急出门 ≤ 2 分 / 强提醒）：`#EF4444`
  * 胶囊深黑底：`#111827`（92% Alpha）
  * 次要文字 / 休眠态：`#64748B`
* **字体层级**：倒计时大数字使用 `tabular-nums` 等宽数字（防数字跳动引起排版抖动），字重 Bold。

### 5.2 页面 1：首页（订阅列表）
```text
+--------------------------------------------+
|  苏州盯车哨兵                      [⚙ 权限] |
+--------------------------------------------+
| [!] 还有 1 项防杀权限未开启，去设置  >     |  <-- 4项全绿后自动隐藏
+--------------------------------------------+
| ● 盯车中 · 剩余 22 分钟自动结束            |  <-- 仅监控运行中显示
|   2路 · 星海广场 → 灵岩山首末站            |
|   第1班: 6分 · 3站    [ 🔥 还有1分出门! ]  |
|   第2班: 14分 · 7站   (3秒前更新)          |
|   [ 召回胶囊 ]       [ ✓ 已上车 · 停止 ]   |
+--------------------------------------------+
| 我的盯车订阅                      (+ 新建) |
|                                            |
| +----------------------------------------+ |
| | 早高峰上班                     [ ON  ] | |
| | 🚌 2路 · 星海广场 → 灵岩山首末站       | |
| | ⏰ 07:50 - 08:30 · 工作日(跳节假日)    | |
| | 🔔 ≤8分提醒 · 步行5分 · 胶囊开         | |
| | -------------------------------------- | |
| | [ ▶ 立即临时盯车 ]           [ 编辑 ]  | |
| +----------------------------------------+ |
|                                            |
| +----------------------------------------+ |
| | 晚高峰回家                     [ ON  ] | |
| | 🚌 2路 · 苏州中心 → 园区行政中心       | |
| | ⏰ 17:55 - 18:40 · 工作日(跳节假日)    | |
| | 🔔 ≤3站提醒 · 步行4分 · 胶囊开         | |
| | -------------------------------------- | |
| | [ ▶ 立即临时盯车 ]           [ 编辑 ]  | |
| +----------------------------------------+ |
|                                            |
|           [ + 添加新的盯车订阅 ]           |
+--------------------------------------------+
```

### 5.3 页面 2：搜站与选线向导（添加订阅第 1 步）
```text
+--------------------------------------------+
| ← 选择监控站点与线路                       |
+--------------------------------------------+
| [ 🔍 输入站名，如：星海广场        ] [搜索]|
+--------------------------------------------+
| ① 选择站点（注意道路/方向）                |
| +----------------------------------------+ |
| | ● 星海广场 (星海街西侧 · 往南)     [✓] | |
| | ○ 星海广场 (星海街东侧 · 往北)         | |
| +----------------------------------------+ |
|                                            |
| ② 选择 1 条公交线路（已拉取实时车况预览）  |
| +----------------------------------------+ |
| | 🚌 2路   开往：灵岩山首末站       (●)  | |
| |    实时：6分·3站(1.2km) | 下班：14分   | |
| +----------------------------------------+ |
| | 🚌 47路  开往：国际教育园         ( )  | |
| |    实时：2分·1站(0.4km) | 下班：9分    | |
| +----------------------------------------+ |
| | 🚌 108路 开往：解放西路           ( )  | |
| |    实时：待发车 (预计 08:15)           | |
| +----------------------------------------+ |
|                                            |
|         [ 下一步：配置时间与提醒 ]         |
+--------------------------------------------+
```

### 5.4 页面 3：新建 / 编辑订阅页（添加订阅第 2 步）
```text
+--------------------------------------------+
| ← 配置盯车规则                      [保存] |
+--------------------------------------------+
| 订阅名称  [ 早高峰上班                  ]  |
| 监控目标  2路 · 星海广场 → 灵岩山  [更换]  |
+--------------------------------------------+
| ⏰ 自动监控时间窗                          |
|   开始时间 [ 07:50 ]  至  结束时间 [ 08:30]|
|   快捷周期 [ 工作日 ]  [ 每天 ]  [ 自定义 ]|
|   星期选择 [一][二][三][四][五][六][日]    |
|   自动跳过中国法定节假日（含调休） [ ON ]  |
+--------------------------------------------+
| 🚶 出门倒计时与强提醒                      |
|   步行到站耗时             [ - ] 5分 [ + ] |
|   强提醒条件  (●)按分钟  ( )按站数  ( )关  |
|   触发阈值：距站 ≤         [ - ] 8分 [ + ] |
|   效果预览：“预计≤8分（提前3分出门）时响铃”|
+--------------------------------------------+
| 📱 触达方式                                |
|   自动弹出顶部悬浮微胶囊（灵动岛） [ ON ]  |
|   锁屏与通知栏常驻卡片             [常开]  |
+--------------------------------------------+
|              [ 删除此订阅 ]                |
+--------------------------------------------+
```

### 5.5 触达面 A：顶部悬浮微胶囊（紧凑态 & 展开态）
```text
【紧凑态 - 正常逼近】
       ╭─────────────────────────────╮
       │ ● 2路  ·  6分 / 3站         │
       ╰─────────────────────────────╯

【紧凑态 - 紧急出门 (0 <= 车到时间 - 步行时间 <= 2)】
       ╭─────────────────────────────╮
       │ 🔥 2路 · 6分  [立即出门!]   │
       ╰─────────────────────────────╯

【紧凑态 - 第1班赶不上，自动聚焦第2班】
       ╭─────────────────────────────╮
       │ ● 2路  ·  下班 14分 (7站)   │
       ╰─────────────────────────────╯

【展开态（单击胶囊平滑展开，点外部或8秒后自动收起）】
   ╭─────────────────────────────────────────╮
   │ 🚌 2路 · 星海广场 (往灵岩山)     刚刚 ↻ │
   │ ─────────────────────────────────────── │
   │ ① 最近一班   6 分钟  (3站 · 1.2km)      │
   │    🚶 步行5分 → 【还有 1 分钟出门！】   │
   │                                         │
   │ ② 下一班车   14 分钟 (7站 · 3.1km)      │
   │ ─────────────────────────────────────── │
   │   [ 暂隐10分 ]    [ ✓ 已上车·今日关闭 ] │
   ╰─────────────────────────────────────────╯
```

### 5.6 触达面 B：桌面小组件（4×2 Glance Widget）
```text
【监控激活态（每15~30秒主动更新）】          【休眠待机态（0后台耗电）】
+--------------------------------------+    +--------------------------------------+
| ● 盯车中 · 早高峰上班          ↻  ✕ |    | ○ 休眠中 · 早高峰上班             ↻ |
| 🚌 2路  星海广场 → 灵岩山            |    | 🚌 2路  星海广场 → 灵岩山            |
|                                      |    |                                      |
|  [  6 分钟  ]   3站 · 1.2km          |    |  下次自动盯车：                      |
|  还有 1 分出门!  下班: 14分 (7站)     |    |  明天 07:50 - 08:30 (工作日)         |
|                          10:05 更新  |    |                   [ ▶ 立即临时盯车 ] |
+--------------------------------------+    +--------------------------------------+
```

### 5.7 触达面 C：锁屏 / 通知栏卡片 & 强提醒
```text
【常驻实时通知（静默更新，锁屏可见）】
+--------------------------------------------+
| 🚌 盯车哨兵 · 2路 (星海广场)      刚刚     |
| 第1班 6分(3站) · 还有1分出门 | 下班 14分   |
| [ 立即刷新 ]   [ 显示胶囊 ]  [ 已上车(关) ] |
+--------------------------------------------+

【一次性强提醒横幅（首次命中阈值时响铃震动）】
+--------------------------------------------+
| 🔔 该准备出门啦！2路快到星海广场了         |
| 距本站 3 站（约 8 分钟），建议 3 分钟后出门|
|                             [ 已上车(停) ] |
+--------------------------------------------+
```

### 5.8 页面 4：防杀后台权限体检页
```text
+--------------------------------------------+
| ← 防杀后台权限体检                         |
+--------------------------------------------+
| 完成以下 4 项授权，确保每天准点自动弹胶囊：|
|                                            |
| 1. 通知权限（锁屏卡片与强提醒）    [✓ 已开]|
| 2. 精确闹钟权限（准点自动启动）    [✓ 已开]|
| 3. 电池优化设为“无限制”            [去开启]|
| 4. 悬浮窗权限（显示顶部小胶囊）    [去开启]|
|                                            |
| ------------------------------------------ |
| 💡 国产手机额外指引（小米/华为/OPPO/vivo） |
| 如发现次日未准时自动唤醒，请前往系统设置   |
| 开启本应用的【允许自启动】与【后台弹出界面】|
|               [ 打开本应用系统详情页 ]     |
+--------------------------------------------+
```

---

## 6. 核心状态机与本地数据模型

### 6.1 监控任务生命周期状态机
```mermaid
stateDiagram-v2
    [*] --> IDLE: 创建订阅(关闭)
    IDLE --> SCHEDULED: 开启订阅并注册Alarm

    SCHEDULED --> MONITORING: 到达startTime(非节假日)
    SCHEDULED --> MONITORING: 点击「立即临时盯车」(30分钟)
    SCHEDULED --> IDLE: 关闭订阅并取消Alarm

    state MONITORING {
        [*] --> POLLING_NORMAL: 启动ForegroundService/通知/胶囊/小组件
        POLLING_NORMAL --> ALERTED: 首次命中提醒阈值(触发一次性强提醒)
        ALERTED --> POLLING_NORMAL: 预测时间+4分或站数+2站(重置为下一班车)
        POLLING_NORMAL --> NETWORK_RETRY: 网络/解密异常(保留旧数据, 30s退避)
        NETWORK_RETRY --> POLLING_NORMAL: 请求恢复成功
    }

    MONITORING --> SNOOZED_TODAY: 点击「已上车/今日关闭」
    MONITORING --> SCHEDULED: 到达endTime自动停服并注册下次Alarm
    SNOOZED_TODAY --> SCHEDULED: 停服销毁胶囊并注册下周期Alarm
```

### 6.2 Room 数据库 Schema

#### 表 1：`bus_subscriptions`
```kotlin
@Entity(tableName = "bus_subscriptions")
data class SubscriptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val stationId: String,
    val stationName: String,
    val stationRoadHint: String = "",
    val stationLat: Double? = null,
    val stationLng: Double? = null,
    val routeId: String,
    val routeName: String,
    val segmentId: String,
    val endStation: String = "",
    val startTimeMinute: Int,        // 0..1439, 如 07:50 = 470
    val endTimeMinute: Int,          // 0..1439, 如 08:30 = 510
    val repeatDaysBitmask: Int,      // bit0=Mon .. bit6=Sun
    val skipCnHolidays: Boolean = true,
    val walkMinutes: Int = 5,
    val alertType: String = "BY_MINUTES", // BY_MINUTES | BY_STATIONS | OFF
    val alertThreshold: Int = 8,
    val enableFloatingPill: Boolean = true,
    val isEnabled: Boolean = true,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)
```

#### 表 2：`monitor_runtime_state`（单行活跃状态，主键固定 `id = 1`）
```kotlin
@Entity(tableName = "monitor_runtime_state")
data class RuntimeSnapshotEntity(
    @PrimaryKey val id: Int = 1,
    val isMonitoring: Boolean = false,
    val isTemporaryMode: Boolean = false,
    val subscriptionId: Long? = null,
    val monitorEndEpochMs: Long = 0L,
    val bus1Status: String = "NO_DATA",
    val bus1Minutes: Int? = null,
    val bus1Stations: Int? = null,
    val bus1DistanceMeters: Int? = null,
    val bus2Status: String = "NO_DATA",
    val bus2Minutes: Int? = null,
    val bus2Stations: Int? = null,
    val leaveTimeText: String? = null,
    val routeStartTime: String? = null,
    val routeEndTime: String? = null,
    val isStale: Boolean = false,
    val lastSuccessEpochMs: Long = 0L,
    val alertedForCurrentBus: Boolean = false,
    val lastAlertedMinutes: Int? = null,
    val lastAlertedStations: Int? = null,
)
```

### 6.3 内置节假日 JSON 格式（`assets/cn_holidays_2026_2027.json`）
```json
{
  "holidays": ["2026-01-01", "2026-01-02", "2026-01-03", "..."],
  "workdays": ["2026-01-04", "..."]
}
```
> 执行智能体应填充 2026 年及 2027 年中国国务院办公厅公布（或标准推算）的法定节假日与调休补班日期，并在 `HolidayCalendar` 中对未覆盖年份优雅回退为普通星期判断。

---

## 7. Android 工程关键避坑清单（执行智能体必读）

1. **`AndroidManifest.xml` 权限与 Android 14/15 前台服务类型（防崩溃）**：
   * 必须声明：`INTERNET`、`POST_NOTIFICATIONS`、`SCHEDULE_EXACT_ALARM`、`RECEIVE_BOOT_COMPLETED`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、`SYSTEM_ALERT_WINDOW`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`。
   * `BusMonitorService` 必须声明 `android:foregroundServiceType="dataSync"`，且启动服务 5 秒内必须调用 `ServiceCompat.startForeground(this, NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)`。
   * 注意 Android 15 对 `dataSync` 有 24 小时内累计 6 小时的运行时限；由于本应用单条订阅上限 3 小时且通勤通常仅 30~60 分钟，完全合规且安全，并建议覆写 `onTimeout(startId: Int, fgsType: Int)` 做安全退场收尾。
2. **Android 12+ 精确闹钟权限兜底**：
   * 调用 `setExactAndAllowWhileIdle` 前必须检查 `alarmManager.canScheduleExactAlarms()`；若未授权，不要抛 `SecurityException` 崩溃，应降级使用 `setAndAllowWhileIdle` 并在首页体检条高亮提示用户去开启。
3. **顶部悬浮微胶囊稳定性**：
   * 严禁把 `BusMonitorService` 直接绑定复杂 Compose UI 到 `WindowManager`（极易因缺少 `ViewTreeLifecycleOwner` / `SavedStateRegistryOwner` 闪退）。请直接使用 XML Layout + `LayoutInflater` + `WindowManager.addView()` 实现，配合 `ObjectAnimator`/`ValueAnimator` 做展开过渡动画。
   * 每次 `onDestroy()` 中必须用 `try { windowManager.removeViewImmediate(view) } catch (_: Exception) {}` 彻底清理浮窗，防止泄漏或重复叠层。
4. **Glance 桌面小组件刷新**：
   * 小组件 UI 中不要直接发网络请求阻塞主线程；`ActionCallback` 里点击 `[立即临时盯车]` 直接发 `Intent` 启动 `BusMonitorService`，点击 `[手动刷新]` 触发单次协程拉接口并更新 `RuntimeSnapshotEntity` 后调用 `BusGlanceWidget().updateAll(context)`。
5. **ProGuard / R8 混淆规则**：
   * 对 `kotlinx.serialization` DTO 类、Room Entity 类保留字段名，防止 Release APK JSON 解析字段丢失。

---

## 8. 单元测试与交付验收标准（Definition of Done）

### 8.1 必须编写并全部通过的 JVM 单元测试（`./gradlew testDebugUnitTest`）
1. **`SuzhouBusDecryptorTest`**：构造已知 `nonce`、`timestamp`、`iv` 与 AES-256-CBC 密文，验证解密结果与明文 JSON 逐字节一致，并验证缺失 header 时抛出明确异常。
2. **`BusStateEvaluatorTest`**：覆盖全部 7 种 `BusArrivalStatus` 状态，并重点测试：
   * 步行 5 分钟、第 1 班车 6 分钟 → 触发「紧急出门态（还有 1 分出门）」；
   * 步行 5 分钟、第 1 班车 3 分钟、第 2 班车 14 分钟 → 第 1 班标灰，胶囊自动切换聚焦第 2 班车（9 分后出门）。
3. **`AlertDeduplicatorTest`**：
   * 序列 `10分 → 8分(触发1次) → 7分(静默) → 5分(静默) → 1分(静默) → 12分(重置) → 8分(再次触发1次)` 全程断言通过。
4. **`NextAlarmCalculatorTest`**：
   * 测试正常工作日推进、跨周末跳到周一、法定节假日自动跳过、调休补班周六自动命中。

### 8.2 构建与真机验收清单
* [ ] `./gradlew testDebugUnitTest` 100% 通过。
* [ ] `./gradlew assembleDebug` 与 `./gradlew assembleRelease` 均能无错编译出可安装 APK。
* [ ] 搜站选线能正确请求并解密苏州公交接口，显示站名、道路方向及该站各线路实时车况。
* [ ] 配置订阅保存后，到点（或点击“立即临时盯车”）能拉起前台服务，同时刷新：**顶部悬浮微胶囊**、**4×2 桌面小组件**、**锁屏常驻实时通知**。
* [ ] 顶部胶囊支持单击展开、点外部/8 秒自动收起、长按拖动记住位置、上滑暂隐 10 分钟、横屏自动隐藏、点击“已上车”彻底退出服务并销毁胶囊。
* [ ] 首次命中阈值时响铃/震动一次，同一班车后续轮询不重复打扰。
* [ ] 到达结束时间后服务自动停止，小组件切回休眠态并显示下一次监控时间。
