# SpeedRunMatch 速通大赛插件实现计划（可执行版）

## 摘要

在 `C:\Users\Jerry\Desktop\Project\Java\SpeedRunMatch` 的空 Kotlin/Gradle 插件骨架上实现单服务器速通大赛：大厅菜单、4-16 人倒计时、等待区传送、组队/动态分队、三世界同种子生成与重生成、BetterRTP 风格安全传送、末地安全时间、末影龙胜负、状态隔离聊天、20 分钟补给、SQLite/MySQL 胜负与速通时间战绩，兼容 Folia/Luminol。

本计划已尽量做到决策完整。执行中若遇到计划未覆盖、无法从仓库/文档确认的问题，或需要产品取舍，向用户提问并给出最小复现/选项，不要自行猜测。

## 参考代码路径

只读参考，不直接复制过时依赖：

- **BetterRTP**：`C:\Users\Jerry\Desktop\Build\BetterRTP`
  - `BetterRTP-Core/src/main/java/me/SuperRonanCraft/BetterRTP/references/rtpinfo/RandomLocation.java`
  - 参考圆形随机点、`getHighestBlockAt`、`ChunkSnapshot`、生物群系/危险方块过滤、异步区块加载。
- **NexusGateway**：`C:\Users\Jerry\Desktop\Project\Java\NexusGateway`
  - 参考现代 Kotlin/Paper 插件结构、`ConfigManager` 校验与热重载、异步任务、Folia 调度、Shadow 重定位、`plugin.yml`。
- **BedwarsRel**：`C:\Users\Jerry\Desktop\Build\BedwarsRel`
  - 只参考队伍/旁观/聊天格式/游戏状态组织。
  - 重点：`common/src/main/java/io/github/bedwarsrel/game/Team.java`、`listener/PlayerListener.java`。
  - NMS 多版本模块与旧依赖全部淘汰，改用 Paper 26.3 API。
- **Worlds 插件源码**：`C:\Users\Jerry\Desktop\Build\worlds`
  - `api/src/main/java/net/thenextlvl/worlds/WorldsAccess.java`
  - `Level.java`、`Dimension.java`、`WorldRegistry.java`
  - `plugin/src/main/java/net/thenextlvl/worlds/WorldsPlugin.java`
  - `plugin/src/main/java/net/thenextlvl/worlds/command/WorldCreateCommand.java`
- **Tumble/Paper API 源码**：`C:\Users\Jerry\Desktop\Project\Java\Tumble`
  - 用于确认 `LivingEntity#setWaypointColor`、`Attribute.WAYPOINT_TRANSMIT_RANGE`、`Player#setRespawnLocation`、Folia 调度器、`ChunkSnapshot`、`AsyncChatEvent`、`PlayerDeathEvent` 等精确签名。
  - 关键文件：`paper-api/src/main/java/org/bukkit/entity/LivingEntity.java`、`paper-api/src/main/java/org/bukkit/entity/Player.java`、`paper-api/src/main/java/org/bukkit/attribute/Attribute.java`。

## 构建与插件元数据

### `build.gradle.kts`

保持 Kotlin 2.5、JVM 25、Shadow 9.x，新增：

```kotlin
repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.thenextlvl.net/releases")
}

dependencies {
    compileOnly("dev.folia:folia-api:26.3.+")
    compileOnly("net.thenextlvl:worlds:4.5.1")
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8")
    implementation("com.zaxxer:HikariCP:7.0.2")
    implementation("org.xerial:sqlite-jdbc:3.49.1.0")
    implementation("com.mysql:mysql-connector-j:9.2.0")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks {
    shadowJar {
        mergeServiceFiles()
        relocate("com.zaxxer.hikari", "com.luminolcraft.speedRunMatch.shaded.hikari")
        relocate("org.sqlite", "com.luminolcraft.speedRunMatch.shaded.sqlite")
        relocate("com.mysql", "com.luminolcraft.speedRunMatch.shaded.mysql")
    }
}
```

构建后验证 SQLite/MySQL 驱动可连接；若 `mergeServiceFiles` 后驱动仍不可用，显式配置重定位后的驱动类名。

### `plugin.yml`

```yaml
name: SpeedRunMatch
version: '${version}'
main: com.luminolcraft.speedRunMatch.Main
api-version: '26.3'
load: POSTWORLD
folia-supported: true
depend: [Worlds]
authors: [NatJerry]

commands:
  speedrun:
    aliases: [sr]
    description: SpeedRunMatch main command

permissions:
  speedrunmatch.admin:
    default: op
  speedrunmatch.play:
    default: true
```

- 不实现 Worlds 延迟重试；`depend` 保证 Worlds 已加载，否则本插件不启用。
- 所有调度使用 Folia API，禁止 `BukkitScheduler`。

## 目录结构

```text
src/main/kotlin/com/luminolcraft/speedRunMatch/
├── Main.kt
├── config/
│   ├── Settings.kt
│   └── Lang.kt
├── schedule/
│   └── Scheduler.kt
├── data/
│   ├── Database.kt
│   ├── PlayerStats.kt
│   └── StatsRepository.kt
├── world/
│   └── WorldManager.kt
├── game/
│   ├── MatchPhase.kt
│   ├── PlayerState.kt
│   ├── MatchPlayer.kt
│   ├── MatchManager.kt
│   └── PlayerManager.kt
├── team/
│   ├── TeamConfig.kt
│   ├── TeamManager.kt
│   └── PartyManager.kt
├── item/
│   ├── LobbyItems.kt
│   └── StatsMenu.kt
├── rtp/
│   └── RtpEngine.kt
├── supply/
│   └── SupplyManager.kt
├── chat/
│   └── ChatManager.kt
├── command/
│   └── SpeedRunCommand.kt
└── event/
    ├── PlayerListener.kt
    ├── ChatListener.kt
    ├── InventoryListener.kt
    ├── WorldListener.kt
    └── EntityListener.kt
```

- 所有事件监听器只放 `event` 包。
- 单处使用的逻辑直接内联；只有复用、需要测试或显著降低嵌套时才抽函数。

## 数据模型与状态机

```kotlin
enum class MatchPhase { PREPARING, IDLE, WAITING, STARTING, GAMING, ENDING }

enum class PlayerState { IDLE, WAITING, GAMING, WATCHING }

data class MatchPlayer(
    val uuid: UUID,
    var state: PlayerState,
    var teamId: String? = null,
    var enteredEnd: Boolean = false,
    var endSafeUntil: Long = 0L,
    var failed: Boolean = false,
    var lastLocation: Location? = null,
    var lastTimeMs: Long? = null
)

data class TeamConfig(val id: String, val name: String, val color: String)
```

- 全局阶段和玩家状态由 `MatchManager`/`PlayerManager` 串行更新。
- 跨区域线程只读并发 Map；写操作调度到 global region。
- 开局记录 `matchStartMs`；胜利时 `elapsed = now - matchStartMs`。
- `endSafeUntil` 使用 `System.currentTimeMillis()` 的毫秒时间戳。

## 实施顺序（按此顺序提交）

1. **构建与骨架**：`build.gradle.kts`、`plugin.yml`、`Main.kt` 初始化/关闭顺序、`Scheduler`。
2. **配置与语言**：`Settings`、`Lang`、默认 `config.yml`/`lang.yml`、MiniMessage、槽位/队伍/队伍数/等待区校验。
3. **数据库**：Hikari、建表/迁移、upsert、缓存、异步封装。
4. **世界管理**：Worlds API 绑定、三世界同种子创建/重生成、`PREPARING` 状态。
5. **玩家/大厅**：状态机、等待区传送、指南针/羽毛、菜单、PDC 防移动。
6. **队伍/组队**：动态分队、邀请、满员清羽毛、暴力拆。
7. **倒计时与 RTP**：人数变化、`STARTING`、批量候选、传送、设置重生点。
8. **游戏事件**：死亡/末地安全时间/龙死/全员失败/断线/离开。
9. **聊天**：四状态隔离、队内/全局。
10. **补给**：20 分钟调度、最小圆、盔甲架/waypoint、驻留、奖励。
11. **命令与重载**：`/sr` 子命令、`setlocation`、`setw`、`reload`。
12. **测试与验收**：单元测试 + DevServer 手工流程。

每个阶段先保证可编译，再接下一阶段；不要先写完整 UI 再补核心逻辑。

## MiniMessage 与默认中文文案

- **默认配置中所有玩家可见文本均为中文**；配置键名、世界键、枚举值保持英文。
- `lang.yml` **所有键值**都按 MiniMessage 解析，包括聊天、广播、title/actionbar、物品名称/lore、菜单名称/lore、错误/成功提示。
- `config.yml` 中所有会显示在游戏里的字符串也必须支持 MiniMessage，当前至少包括：
  - `teams.<id>.name`
  - `teams.<id>.color`
  - 后续新增的任何展示字段
  - 非展示字段（世界键、数据库、数字、Material、粒子名）保持原样。
- 队伍显示：
  - `teams.<id>.name` 是完整 MiniMessage 展示名，可含纯色或渐变。
  - `teams.<id>.color` 是 MiniMessage 颜色标签（如 `<red>`、`<#1E90FF>`），用于聊天中给玩家名/前缀上色。
  - 聊天显示使用 `name` 原样，玩家名用 `color` 包裹；不要把玩家名直接拼进 MiniMessage 字符串，应使用 `Component.text(player.name)` 作为占位符。
- 默认配色原则：**不要全部纯色，也不要全部渐变**。标题/队伍名/重要广播用渐变；普通状态、坐标、提示、错误/成功用纯色。默认 8 个队伍中 4 个纯色、4 个渐变。
- 默认 `teams`（中文名）：
  - `red`：`name: "<red>红队</red>"`，`color: "<red>"`
  - `blue`：`name: "<gradient:#1E90FF:#00BFFF>蓝队</gradient>"`，`color: "<#1E90FF>"`
  - `green`：`name: "<gradient:#00FF7F:#32CD32>绿队</gradient>"`，`color: "<#00FF7F>"`
  - `yellow`：`name: "<yellow>黄队</yellow>"`，`color: "<yellow>"`
  - `aqua`：`name: "<gradient:#00FFFF:#40E0D0>青队</gradient>"`，`color: "<aqua>"`
  - `white`：`name: "<white>白队</white>"`，`color: "<white>"`
  - `pink`：`name: "<gradient:#FF69B4:#FFB6C1>粉队</gradient>"`，`color: "<#FF69B4>"`
  - `gray`：`name: "<gray>灰队</gray>"`，`color: "<gray>"`
- `lang.yml` 默认风格示例：
  - `prefix`：`<gradient:#00E5FF:#00FFAA>速通大赛</gradient> <dark_gray>»</dark_gray>`
  - 标题/开始/胜利：渐变
  - 倒计时数字、坐标、普通提示：纯色
  - 错误：`<red>`；成功：`<green>`；次要信息：`<gray>`
- 直接用 Paper 自带 Adventure MiniMessage 解析；不额外做预解析缓存或自定义异常兜底。非法 MiniMessage 的处理交给 Paper 及其 fork 服务端现有实现。
- 占位符用 `TagResolver`/`Placeholder.component`，数值/玩家名不要直接字符串拼接后交给 MiniMessage。

## 等待区（WAITING 传送）

### 配置与命令

- `config.yml` 新增：
  ```yaml
  waiting-location:
    world: "world"
    x: 0.0
    y: 64.0
    z: 0.0
    yaw: 0.0
    pitch: 0.0
  ```
- **包含 `world` 字段**（默认大厅世界 `world`）。
- 新命令 `/sr setw`（唯一命令名，不加别名）：
  - 权限 `speedrunmatch.admin`。
  - 取 sender 当前 `world/x/y/z/yaw/pitch` 写入 `config.yml` 的 `waiting-location`。
  - 写入后发送成功提示（含世界与坐标）。
- Tab 补全包含 `setw`。

### 传送规则

- `IDLE → WAITING`（加入游戏）：
  - 状态改为 `WAITING` 后，把玩家传送到等待区（waiting-location 的 world + xyz/yaw/pitch），用 `teleportAsync`。
  - `waiting-location` 任一字段缺失/非法、或 world 不存在时**不传送**，玩家留在原地，不报错。
- 玩家在 `WAITING` 状态断线后重连：
  - 重新进入服务器时若状态仍为 `WAITING`，再次传送到等待区。
- `WAITING → IDLE`（`/sr leave`、被移出队列）：
  - 一律传送到大厅坐标 `teleport-location`（含 world），不回加入前的位置。
- `WAITING → STARTING → GAMING`：走 RTP 流程，与等待区无关。
- 游戏结束/`WATCHING` 回大厅：仍用 `teleport-location`。
- 倒计时取消（人数不足）时玩家保持 `WAITING`，继续留在等待区，不传送。

## 世界管理

- 世界键：
  - `speedrunmatch:match` → `Dimension.OVERWORLD`
  - `speedrunmatch:match_nether` → `Dimension.THE_NETHER`
  - `speedrunmatch:match_the_end` → `Dimension.THE_END`
- 每次准备生成 **一个** `SecureRandom.nextLong()`，三个世界共用；日志打印一次。
- 创建：
  - `Level.builder(key).dimension(dim).seed(seed).build().create()`
  - 成功后 `WorldsAccess.access().worldRegistry.register(level, true)`
- 已存在：
  - `WorldsAccess.access().regenerate(world) { it.seed(seed) }`
- 不设置 `match` 出生点。
- 初始化时 `PREPARING`，三世界全部完成后 `IDLE`。
- 重生成失败：重试一次；仍失败则 `delete` + `create`；再失败保持 `PREPARING` 并广播管理员。
- 世界引用保存为 `World` 对象，不依赖 `World#getName()`；比较键时使用 `world.key().asString()`。
- 游戏结束清理补给后，异步重生成三世界；新局必须等待 `PREPARING` 结束。

## 队伍与组队

### 队伍数量与上限

- `N` = 当前 `WAITING` 玩家数。
- `P` = 当前实际组队数量（人数 >=2 的 party）。
- `teamCount = min(配置队伍数, max(4, P))`
- `maxTeamSize = min(ceil(N / teamCount), ceil(N / 4))`
- `teamCount >= 4` 时实际就是 `ceil(N / teamCount)`；`ceil(N/4)` 是硬上限。
- `teams` 至少 4 个；默认 8 个，可继续添加；不限制最多数量。
- 无组队默认：16 人 4 队各 4；15 人 `4/4/4/3`；11 人 `3/3/3/2`；4 人 4 队各 1。

### 分队算法

1. 计算 `teamCount`、`maxTeamSize`，创建空队伍列表。
2. 组队按人数从大到小排序；同大小按创建时间。
3. **优先每个组队单独占一个队**：按顺序放入第一个空队。
4. 组队数量超过 `teamCount` 时，剩余组队才合并：
   - 放入“当前人数最少且放入后不超过 `maxTeamSize`”的队伍；同人数按配置顺序。
5. 单人同样优先单独占队：
   - 若还有空队，每个单人依次占一个空队。
   - 空队用完后，放入“当前人数最少且放入后不超过 `maxTeamSize`”的队伍。
6. 若任何组队或单人放不下（碎片化）：
   - **暴力拆**：清空全部组队关系，把所有玩家当单人重新执行 5。
   - 被拆散玩家收到 `lang.yml` 通知。
   - 绝不因组队碎片阻止开局。
7. 若某个组队人数已超过 `maxTeamSize`（人数下降导致），先暴力拆散该组队为单人，再执行 1-6。

### 组队邀请

- `WAITING` 且 `maxTeamSize >= 2` 且所在组队未满时，第一格给羽毛。
- 羽毛右键另一名 `WAITING` 玩家：
  - 目标组队已满 → 提示“他组建的队伍已满”。
  - 否则创建邀请，60 秒过期，可多个待处理。
- 被邀请者收到可点击按钮：
  - `/sr team accept <玩家>`
  - `/sr team deny <玩家>`
- 接受时合并双方组队；合并后人数 > `maxTeamSize` 则拒绝并提示对方队伍已满。
- 组队人数达到 `maxTeamSize`：清除该组队所有成员羽毛。
- `WAITING` 人数下降导致组队超限：**暴力拆散该组队为单人**并通知成员。
- 离开 `WAITING`、开局、游戏结束清理组队与邀请。

## 倒计时

- 默认最少 4、最多 16，可配置。
- 达到最少：30 秒。
- 达到最多：若剩余 >15 秒改为 15 秒；已 <=15 秒不变。
- 人数降到 15 及以下但 >= 最少：保持当前剩余。
- 人数 < 最少：取消倒计时。
- 再次达到最少：重新 30 秒。
- 世界未就绪：停在 0 并提示等待。
- 倒计时结束：`phase = STARTING`；玩家仍 `WAITING`。

## 随机传送（RTP）

### 候选生成

- 半径 24362，圆心 (0,0)。
- 均匀圆盘：`r = radius * sqrt(random)`，`theta = 2π * random`。
- 玩家随机排序，逐个确定位置，避免固定偏置。

### 地形校验

对每个候选：

1. `world.getChunkAtAsync(x >> 4, z >> 4, true) { chunk -> ... }`
2. 在区块回调线程取 `ChunkSnapshot`。
3. `y = snapshot.getHighestBlockYAt(localX, localZ)`。
4. 顶部方块必须为固体；排除水/岩浆/粉末雪/火/仙人掌等危险方块。
5. 脚部 `y+1`、头部 `y+2` 必须是空气或非窒息方块。
6. 生物群系黑名单：
   - 所有 `ocean`/`deep_*ocean` 等海洋类
   - `plains`、`sunflower_plains`、`snowy_plains` 等平原类
   - `lush_caves`、`dripstone_caves`、`deep_dark`
   - `mushroom_fields`、`meadow`
   - `windswept_hills`、`windswept_gravelly_hills`
   - `pale_garden`、`frozen_river`、`snowy_beach`
   - `stony_shore`、`desert`、`badlands`、`eroded_badlands`
7. 与已确定玩家 XZ 距离 `>= 1000`。

### 批处理与兜底

- 默认每批 8 个候选，最多 12 批，总超时 45 秒。
- 先严格 1000 格。
- 多批仍失败：允许最小距离 700（1000-300），选“与已定玩家最小距离最大”的合法候选。
- 仍失败：从半径 24362 以外开始，按批次逐步扩大半径，**无外层上限**。
- 超时：选已找到的最佳合法候选；完全无候选则用 `match.getSpawnLocation()` 并记录警告。
- 计算期间 action bar 只显示“正在计算传送位置”，**不显示 X/Y**；内部仍可统计进度用于日志。

### 传送与重生点

- 全部位置确定后统一 `teleportAsync`。
- 清空背包/效果，生存模式，回满血/饥饿。
- **每个玩家传送成功后立即调用 `player.setRespawnLocation(teleportLocation, true)`**，把重生点设在自己的传送点，不使用世界出生点。
- 不监听 `PlayerRespawnEvent` 去修改普通重生位置；原版重生会直接使用上面设置的重生点。
- 全部成功后 `phase = GAMING`、玩家 `GAMING`，广播开始，启动补给计时。
- 单个失败重试；连续失败移出本局并继续。
- 玩家 `/sr leave` 或游戏结束回大厅时，调用 `player.setRespawnLocation(null, true)` 清除赛场重生点，避免大厅死亡回到赛场。

## 死亡、末地安全时间、胜负

### 末地安全时间

- 配置项：`end-safe-seconds: 5`，默认 5 秒。
- 进入末地：
  - `GAMING` 玩家通过 `PlayerChangedWorldEvent` 从非末地进入 `match_the_end` 时：
    - `enteredEnd = true`
    - `endSafeUntil = now + end-safe-seconds * 1000`
  - 玩家离开末地再进入，重新给满安全时间。
- 重连：
  - `gaming-disconnect = rejoin` 且重连后恢复到末地时，**只恢复剩余安全时间，不重置**。
  - 即保留断线前的 `endSafeUntil`；若已过期则没有安全时间。
  - 重连恢复流程必须避免触发“进入末地给满 5 秒”的逻辑；用恢复标记区分。
- 安全时间判定：
  - 仅当玩家当前在 `match_the_end` 且 `now < endSafeUntil` 时生效。
  - 离开末地后不跨世界生效。
- 安全时间内死亡：
  - `keepInventory = true`、`keepLevel = true`，死亡不掉落。
  - 不标记失败，状态保持 `GAMING`。
  - **安全时间重置**：死亡事件中立即 `endSafeUntil = now + end-safe-seconds * 1000`。
  - 按原版逻辑重生；重生点使用开局设置的个人传送点，不额外监听重生事件。
- 安全时间结束后死亡：
  - 按原版逻辑：`keepInventory = false`、`keepLevel = false`，正常掉落。
  - `failed = true`，原版重生后切换 `SPECTATOR`、状态 `WATCHING`。
  - 传送至随机存活 `GAMING` 玩家；没有则留在末地出生点。
  - 聊天提示 `/sr leave`。

### 未进入末地死亡

- `keepInventory=false`、`keepLevel=false`。
- 原版重生，重生点为开局传送后通过 API 设置的个人传送点。
- 不监听普通重生事件去改位置。
- 状态保持 `GAMING`。

### 主动观战

- 游戏进行中菜单进入 → `SPECTATOR`、`WATCHING`。
- 传送到随机存活 `GAMING` 玩家，并提示 `/sr leave`。

### 末影龙

- `EntityDeathEvent`，类型 `ENDER_DRAGON`，世界 `match_the_end`。
- 击杀者 = `event.damageSource.causingEntity`。
- 该玩家队伍获胜；该队全员 `wins+1`，更新 `last_time_ms`/`best_time_ms`。
- 其他参赛者 `losses+1`。
- 龙未死且所有参赛者都 `failed`：全员失败，所有参赛者 `losses+1`。

### 断线与离开

- `gaming-disconnect` 配置：
  - `rejoin`：重连恢复 `GAMING`，回断线位置；不可用回 `match` 默认出生点。
  - `spectate`：重连进入 `WATCHING`。
  - 断线不标记失败、不触发全员失败；离线玩家仍按队伍结算。
  - `rejoin` 恢复到末地时安全时间只恢复剩余值，不重置。
  - `WAITING` 状态断线重连：传送到等待区（见“等待区”一节）。
- `/sr leave`：
  - `WAITING`：退出队列/组队，传送到大厅 `teleport-location`。
  - `GAMING`：标记失败，转旁观后回大厅 `teleport-location`。
  - `WATCHING`：直接回大厅 `teleport-location`。
  - `IDLE`：提示不在比赛中。
  - 回大厅时清除个人重生点。

## 聊天

- `AsyncChatEvent` 取消后手动发送。
- 接收规则：
  - `IDLE` → 仅 `IDLE`
  - `WAITING` → 仅 `WAITING`
  - `GAMING` → 队内：同队 `GAMING` + `WATCHING`；全局：所有 `GAMING` + `WATCHING`
  - `WATCHING` → 仅 `WATCHING`
- 默认队内；`!`、`@`、`！` 开头为全局，发送前去掉前缀。
- 格式、颜色、全局标记全部来自 `lang.yml` MiniMessage。
- 队伍名使用配置的 MiniMessage `name`；玩家名用 `color` 包裹，并通过组件占位符插入。

## 大厅物品与菜单

- 槽位 0-based：
  - 指南针 `4`
  - 羽毛 `0`
  - 菜单加入 `0`
  - 菜单战绩 `8`
- `IDLE` 指南针右键打开 9 格菜单：
  - 第 0 格钻石剑：加入/观看。
  - 第 8 格钟：显示胜场、负场、最近速通时间（`X分Y秒`，超过 1 小时 `X小时Y分Z秒`）、超越百分比；点击无操作。
  - 其余浅灰玻璃板。
- `WAITING`：第一格羽毛（组队未满）；无指南针。
- `GAMING`/`WATCHING`：无大厅物品。
- PDC 标记所有插件物品；拦截点击/拖拽/丢弃/换手/容器移动/拾取。
- 死亡掉落剔除标记物品；重生/状态变化后刷新。
- 菜单打开前异步读战绩；失败显示“加载失败”。

## 补给

- 进入 `GAMING` 后 20 分钟首刷，之后每 20 分钟。
- 已有未领取补给则跳过本次。
- 取 `match` 主世界所有 `GAMING` 玩家；0 人跳过。
- 选 `max(1, floor(n/2))` 名随机玩家。
- 最小包围圆：
  - 全体主世界玩家一个圆。
  - 被选玩家一个圆。
  - Welzl 算法，1 点半径 0，2 点取中点/半距，共线取最远两点。
- 两圆心连线中点 + x/z 各 `[-50, 50]` 随机偏移。
- 在该点找安全地表；非法重试偏移最多 32 次；仍失败退回被选玩家位置。
- 广播坐标给 `GAMING`/`WATCHING`；半径 3 持续粒子（默认 `END_ROD`）。
- 盔甲架：
  - `setInvisible(true)`、`setInvulnerable(true)`、`setMarker(true)`、`setGravity(false)`、`setSmall(true)`、`setBasePlate(false)`。
  - `setWaypointColor(Color.BLUE)`。
  - `Attribute.WAYPOINT_TRANSMIT_RANGE` baseValue = 100000。
  - 区块插件票据强制加载。
- 首个玩家进入半径 3：waypoint 改红色并广播一次。
- 每人累计驻留秒数；离开暂停不重置；第一个满 30 秒的玩家获得补给。
- 发放：
  - 随机 `min-items..max-items`（默认 2-4）。
  - 按概率权重 **有放回** 抽取，可重复。
  - 背包满掉落脚下。
- 默认池：经验之瓶 0.65、钻石块 0.30、钻石 0.70、青金石 0.95、铁锭 0.95、金锭 0.95。
- **领取后立即移除盔甲架/粒子/区块票据并广播**；游戏结束只兜底清理未领取补给。

## 数据持久化

- HikariCP；SQLite 或 MySQL。
- MySQL `properties` 动态处理：
  - 对每个 key 反射查找 `HikariConfig.setXxx` 并调用。
  - 无 setter 的 key 调用 `addDataSourceProperty`。
- SQLite 单连接池，文件路径可配置。
- 表 `speedrun_stats`（表名可配置）：
  - `uuid` 主键、`name`、`wins`、`losses`、`best_time_ms`、`last_time_ms`。
- 启动建表；旧表缺列用 `ALTER TABLE ... ADD COLUMN` 补齐。
- Upsert：
  - SQLite `ON CONFLICT(uuid) DO UPDATE`
  - MySQL `ON DUPLICATE KEY UPDATE`
- 结算：
  - 胜利队全员 `wins+1`，更新 `last_time_ms=elapsed`，`best_time_ms=min(old, elapsed)`。
  - 其他参赛者 `losses+1`。
  - 失败不更新时间。
  - 断线按队伍结算；`/sr leave` 的 `GAMING` 按失败。
- 百分比：
  - `best_time_ms IS NOT NULL` 的玩家参与。
  - `best_time_ms` 比当前玩家慢的人数 / 有成绩总人数 * 100，向下取整。
  - 无成绩“暂无”；总人数 1 时 0%。
- 异步 DB + `ConcurrentHashMap` 缓存；禁用 flush/close。

## 配置、语言、命令

### `config.yml`

包含：`min-players`、`max-players`、`gaming-disconnect`、`end-safe-seconds`、`countdown`、`teams`、`items`、`supply`、`rtp`、`worlds`、`teleport-location`、`waiting-location`、`database`。

- `end-safe-seconds: 5`：进入末地后的安全时间。
- `teams` 子键顺序决定分队优先级；默认 8 个，可添加更多，至少 4 个；`name`/`color` 支持 MiniMessage，默认中文队名、4 纯色 + 4 渐变。
- `waiting-location`：`world/x/y/z/yaw/pitch`，由 `/sr setw` 写入 sender 当前完整位置。
- 所有玩家可见文本放 `lang.yml`，全部中文并支持 MiniMessage；默认混合使用纯色与渐变。
- `teleport-location` 含 `world/x/y/z/yaw/pitch`。
- MySQL `properties` 示例保持用户给定 key；代码不写死。

### 命令

| 命令 | 行为 | 权限 |
|---|---|---|
| `/sr` | 帮助 | 无 |
| `/sr reload` | 只重载 config/lang；数据库变更不应用，需重启 | `speedrunmatch.admin` |
| `/sr setlocation` | 写入 sender 位置（大厅坐标 teleport-location）到 config | `speedrunmatch.admin` |
| `/sr setw` | 写入 sender 位置 world/xyz/yaw/pitch 到 config 的 waiting-location | `speedrunmatch.admin` |
| `/sr leave` | 退出队列/比赛/观战 | `speedrunmatch.play` |
| `/sr team accept <玩家>` | 接受邀请 | `speedrunmatch.play` |
| `/sr team deny <玩家>` | 拒绝邀请 | `speedrunmatch.play` |

- Tab 补全：子命令 + 在线玩家名。

## 关键实现细节与坑

- `WorldsAccess.access()` 只能在 Worlds 已启用后调用；`depend` 已保证。
- 世界键比较用 `world.key().asString()`，不要用 `World#getName()`。
- `ChunkSnapshot` 在区块加载回调线程取，后续校验可丢到 async；不要跨线程访问 `Chunk`。
- Folia：玩家/实体操作走 entity scheduler；方块/区块走 region scheduler；全局状态走 global region；DB 走 async。
- `AsyncChatEvent` 取消后必须只发给目标 audience，避免原版广播泄漏。
- `LivingEntity#setWaypointColor` 在 Tumble API 中确认存在；同时设置 `WAYPOINT_TRANSMIT_RANGE`。
- Shadow 重定位驱动后验证 `jdbc:sqlite:` 和 `jdbc:mysql:` 均能连接。
- `/sr reload` 不重建数据库连接池；配置中数据库字段变更提示需重启。
- 等待区 `world` 字段缺失/世界不存在时不传送、不报错。
- 末地安全时间只在玩家当前位于 `match_the_end` 时生效；离开末地不跨世界保护。
- 重连恢复到末地时保留剩余 `endSafeUntil`，不要走“进入末地重置”的逻辑。
- 安全时间内死亡必须重置 `endSafeUntil`，且 `PlayerDeathEvent` 中设置 `keepInventory=true`、`keepLevel=true`。
- 开局传送后必须 `player.setRespawnLocation(location, true)`；不要监听普通 `PlayerRespawnEvent` 改位置。
- `/sr leave` 或游戏结束回大厅时清除个人重生点，避免大厅死亡回到赛场。
- 组队满员清羽毛、超限暴力拆、开局碎片化暴力拆，三者都要有 `lang.yml` 中文通知文案。

## 测试与验收

### 单元测试

- 等待区：
  - `waiting-location`（含 world）解析，缺失/非法值回退。
  - `IDLE→WAITING` 触发等待区传送；`waiting-location` 未配置或 world 不存在时不传送。
  - `WAITING` 断线重连再次传送等待区。
  - `/sr leave`（WAITING/GAMING/WATCHING）一律回 `teleport-location`。
  - `/sr setw` 写入 config 后读回 world/坐标一致。
- 分队：
  - 16/15/11/4 人无组队。
  - 8 个 2 人队、3 人队、配置 10 队。
  - 组队优先单独成队，超过 `teamCount` 才合并。
  - 单人优先单独成队，空队用完后补位。
  - 碎片化时暴力拆散为单人并重新分配，游戏仍可开始。
  - `maxTeamSize` 上限。
- 组队：满员清羽毛；右键满员提示；合并超限拒绝；WAITING 人数下降超限暴力拆。
- 倒计时：4→30；16→15；15 秒内到 16 不变；降到 3 取消；回到 4 重新 30；世界未就绪暂停。
- RTP：海洋/平原/洞穴/黑名单群系拒绝；脚/头空间拒绝；非地表拒绝；1000/700 距离；半径外无上限扩圈；action bar 文本不含 X/Y。
- 补给：最小圆、中心偏移、件数范围、有放回权重抽取、30 秒暂停不重置、领取后清理。
- 聊天：四状态隔离；全局前缀；WATCHING 仅 WATCHING；中文队伍名/玩家名 MiniMessage 正确渲染。
- 末地安全时间：
  - 进入末地设置 5 秒。
  - 安全期内死亡：不标记失败、`keepInventory`/`keepLevel=true`、安全时间重置。
  - 安全期外死亡：正常掉落、失败、旁观。
  - 离开末地后再进入重新给满 5 秒。
  - 重连恢复到末地只恢复剩余安全时间，不重置。
- 重生点：开局传送后每个玩家 `respawnLocation` 等于个人传送点；未进入末地死亡按该点重生，不回到世界出生点；离开比赛后重生点清除。
- 数据库：SQLite 临时文件建表/upsert/读取；`best_time_ms` 取最小；`last_time_ms` 更新；百分比；MySQL properties 动态分流；reload 不重连。
- 配置：队伍数由 key 推导；少于 4 队拒绝开局；非法槽位/人数/半径/安全时间回退默认值；默认文案为中文。

### DevServer 手工验收

- Worlds 4.5.1 + 插件启动无 Folia 线程错误；三世界同种子创建；`match` 出生点未被插件修改。
- `/sr setw` 写入 world/xyz/yaw/pitch，config 中 waiting-location 正确；IDLE 加入游戏后传送到等待区（含跨世界）；`/sr leave` 从 WAITING 回大厅 teleport-location；等待区未配置时加入不传送。
- 4 人 30 秒；16 人 15 秒；倒计时结束先计算传送，再进 `GAMING`；进度条只显示“正在计算传送位置”。
- 传送位置地表、非黑名单、距离满足 1000 或必要 700；外层搜索无上限但 45 秒超时。
- 开局传送后每个玩家重生点为其传送点；末地前死亡在该点重生，不回到世界出生点；离开比赛后重生点清除。
- 末地前死亡原版重生；进入末地 5 秒内死亡不掉落、可复活并重置安全时间；5 秒后死亡正常掉落、变旁观并提示 `/sr leave`；离开末地再进入重新获得 5 秒。
- 断线重连恢复到末地时，只剩余原安全时间，不重新给满；WAITING 断线重连回等待区。
- 主动观战随机跟随存活玩家。
- 龙死：队伍胜/负/最近时间/最佳时间入库；全员失败且龙未死：全员失败。
- 20/40 分钟补给：广播、蓝色 waypoint、进入变红、30 秒发 2-4 件、领取立即清理。
- 菜单战绩显示胜/负/最近时间/百分比；大厅物品不可移动/丢弃/换手。
- 默认所有玩家可见文本为中文；队伍名红/黄/白/灰纯色，蓝/绿/青/粉渐变；标题/广播渐变、普通提示纯色，整体不单调。
- 组队优先单独成队、超出队伍数才合并；单人优先单独成队；满员清羽毛、满员提示、超限暴力拆、碎片化暴力拆后正常开局。
- 四状态聊天隔离；WATCHING 发言仅 WATCHING 可见；中文渐变队伍名在聊天中正确显示。
- `/sr reload` 不应用数据库变更；`setlocation`、`setw`、`leave`、`team accept|deny` 正常。
- SQLite/MySQL 各跑一局，重启后数据保留；MySQL 新增任意 `properties` 键生效。

## 假设与默认值

- 默认所有玩家可见文本为中文；配置键名/枚举值英文。
- 等待区命令只用 `/sr setw`（无别名）；`waiting-location` 含 `world/x/y/z/yaw/pitch`，由命令写入 sender 完整位置。
- `waiting-location` 未配置、字段非法或 world 不存在时 `IDLE→WAITING` 不传送、不报错。
- 玩家从 WAITING 退出（`/sr leave` 等）一律传送到大厅 `teleport-location`，不回加入前位置。
- `WAITING` 断线重连再次传送到等待区。
- 末地安全时间默认 5 秒，可配置；只在当前位于 `match_the_end` 时生效。
- 安全期内死亡保持物品/经验，不标记失败，重生后仍为 `GAMING`。
- 安全期内死亡立即重置安全时间；离开末地再进入也重新给满安全时间。
- 重连恢复到末地只恢复剩余安全时间，不重置。
- 安全期外死亡按原版掉落并转旁观。
- 开局传送后每个玩家重生点设为其传送点；离开比赛清除。
- 补给默认 2-4 件；概率作为权重，有放回抽取。
- 补给 20 分钟首刷，之后每 20 分钟；已有未领取补给跳过。
- 队伍数不限制 8；`maxTeamSize` 硬上限 `ceil(N/4)`，实际 `ceil(N/teamCount)`。
- 组队不能超过 `maxTeamSize`；超限/碎片化一律暴力拆。
- 分队时组队优先各自单独成队，超过 `teamCount` 才合并；单人同样优先单独成队。
- 断线由 `gaming-disconnect` 决定重连恢复还是旁观；断线不标失败、不触发全员失败。
- 只记录胜场、负场、最佳时间、最近速通时间；不记录击杀/死亡。
- 最近时间仅胜利局更新；百分比基于最佳时间。
- 观战传送到随机存活 `GAMING`；无存活留出生点。
- 世界命名空间 `speedrunmatch`；大厅 `world`；三世界同种子。
- 不设置 `match` 世界出生点；个人重生点由开局传送后 API 设置。
- 槽位 0-based：指南针 4、羽毛 0、菜单加入 0、战绩 8。
- 开局清空背包/效果，不发初始装备；死亡掉落。
- 不实现记分板、队伍选择菜单、地图边界、额外初始物资。
- RTP 外层搜索无上限但受 45 秒超时；极端失败用 `match` 默认出生点并警告。
- `lang.yml` 全部键值支持 MiniMessage；`config.yml` 中会展示的字符串（至少队伍 `name`/`color`）支持 MiniMessage；默认配色混合纯色与渐变。

## 完成定义（DoD）

- `gradlew build` 成功，产物 `build/libs/SpeedRunMatch-*.jar`。
- 单元测试全部通过。
- DevServer 手工验收全部通过，无 Folia 线程错误、无数据库连接泄漏、无跨状态聊天泄漏。
- 末地安全时间行为符合：进入 5 秒、期内死亡不掉落且重置、期外死亡掉落旁观、重连只恢复剩余。
- RTP 进度文本为“正在计算传送位置”，不含 X/Y。
- 开局传送后每个玩家重生点为其传送点；未进入末地死亡不回世界出生点；离开比赛清除重生点。
- `/sr setw` 写入 waiting-location（含 world）；`IDLE→WAITING` 传送到等待区；`/sr leave` 从 WAITING 回大厅坐标。
- 默认玩家可见文本全部中文；`lang.yml` 与队伍展示名支持 MiniMessage；默认配置有明显纯色/渐变层次。
- `/sr reload`、`/sr setlocation`、`/sr setw`、`/sr leave`、`/sr team accept|deny` 可用。
- SQLite 与 MySQL 均能完成一局并持久化胜负/时间。
- 代码按 `event`/`command`/`chat`/`schedule`/`data`/`world` 等包组织；单处逻辑不过度抽方法。
