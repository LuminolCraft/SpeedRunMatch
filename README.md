# SpeedRunMatch

单服务器「速通大赛」插件：玩家在大厅组队/排队，倒计时开始后被随机传送到三世界同种子地图，击败末影龙即获胜，战绩持久化到 SQLite/MySQL。

基于 Kotlin + Paper/Folia API 编写，完整支持 Folia/Luminol 的线程模型（全部调度走 Folia API，不使用 `BukkitScheduler`）。

## 功能

- **比赛流程**：`PREPARING → IDLE → WAITING → STARTING → GAMING → ENDING` 六阶段状态机。
  - 4–16 人（可配置），达到最少人数开始倒计时，达到最多人数倒计时缩短为 `max-reached-seconds`。
  - 倒计时结束后先异步计算传送点，再进入 `GAMING`。
- **三世界同种子**：`match` / `match_nether` / `match_the_end`（命名空间 `speedrunmatch`），每局结束异步删除并按同一种子重建，保证公平。
- **BetterRTP 风格随机传送**：圆形候选 + 批量异步 `ChunkSnapshot` 校验，过滤黑名单群系、海洋、洞穴、危险方块，要求地表、脚/头空间与安全距离（默认 1000，必要时放宽到 700），45 秒超时兜底到世界出生点。
- **队伍与组队**：
  - 默认 8 支队伍（红/蓝/绿/黄/青/白/粉/灰），名称与颜色支持 MiniMessage。
  - 组队邀请（`/sr team accept|deny`，60 秒有效），动态分队算法：组队/单人优先单独成队，超出队伍数才合并，人数超限或碎片化时暴力拆散。
- **死亡与胜负**：
  - 进入末地获得 5 秒（可配置）安全时间：期内死亡保留物品经验并重置计时，期外死亡正常掉落并转观战。
  - 开局传送后设置个人重生点，离开比赛时清除。
  - 击杀末影龙的队伍获胜；全员失败则本局无人获胜。
  - 断线行为可配 `rejoin`（恢复到断线位置，只恢复剩余安全时间）或 `spectate`。
- **状态隔离聊天**：大厅/等待/比赛中/观战四种状态各自隔离，比赛中默认队伍频道，消息以 `!` 或 `@`（含全角 `！`）开头为全局频道。
- **补给空投**：默认每 20 分钟一次，广播 + waypoint 标记，玩家驻留 30 秒后掉落 2–4 件物资，领取后立即清理。
- **大厅与菜单**：大厅物品（比赛菜单指南针、组队羽毛、战绩时钟），不可移动/丢弃/换手；菜单显示当前阶段、加入按钮与个人战绩（胜/负/最近时间/最佳时间百分比）。
- **战绩持久化**：SQLite（默认）或 MySQL，HikariCP 连接池，表 `speedrun_stats`（`uuid`、`name`、`wins`、`losses`、`best_time_ms`、`last_time_ms`），异步写入并在禁用时等待在途写入完成。
- **中文默认文案**：`lang.yml` 默认值全部中文，MiniMessage 格式，纯色与渐变分层。

## 环境要求

| 项 | 版本 |
| --- | --- |
| 服务端 | Folia / Luminol（Paper 系 26.3 API） |
| Java | 25（Gradle toolchain 自动处理） |
| 依赖插件 | [Worlds](https://repo.thenextlvl.net/releases) 4.5.1（`plugin.yml` 中 `depend: [Worlds]`，缺失则本插件不启用） |
| 数据库 | SQLite（内置，默认）或 MySQL |

## 构建

```bash
# Windows
gradlew build

# Linux / macOS
./gradlew build
```

产物：`build/libs/SpeedRunMatch-<version>-all.jar`（Shadow fat jar）。

```bash
# 只跑单元测试
./gradlew test
```

单元测试覆盖：分队算法、倒计时、结算、补给几何、聊天分发、配置回退、战绩仓储（SQLite 内存库）。

> 依赖为 `compileOnly`，运行时由服务端提供 `folia-api` 与 `worlds`；HikariCP 与 MySQL 驱动已重定位到 `com.luminolcraft.speedRunMatch.shaded.*`，`sqlite-jdbc` 因 JNI 原生类名限制**不重定位**。

## 安装

1. 安装 Worlds 4.5.1（以及对应 Folia/Luminol 服务端）。
2. 把 `SpeedRunMatch-<version>-all.jar` 放入 `plugins/`。
3. 启动服务器，生成 `plugins/SpeedRunMatch/config.yml` 与 `lang.yml`。
4. 站到大厅位置执行 `/sr setlocation`，站到等待区执行 `/sr setw`。
5. `/sr reload` 应用配置。

## 配置要点（config.yml）

| 键 | 默认值 | 说明 |
| --- | --- | --- |
| `min-players` / `max-players` | `4` / `16` | 达到最少人数开始倒计时；达到最多人数倒计时缩短 |
| `countdown.min-reached-seconds` / `max-reached-seconds` | `30` / `15` | 刚满员与满上限时的倒计时秒数 |
| `end-safe-seconds` | `5` | 进入末地后的安全时间，`0` 关闭 |
| `gaming-disconnect` | `rejoin` | 断线行为：`rejoin` 恢复比赛 / `spectate` 转观战 |
| `teams` | 8 支队伍 | 队伍 id、MiniMessage 名称与颜色；少于 4 支禁止开局 |
| `items.*-slot` | 羽毛 `0`、指南针 `4`、加入 `0`、战绩 `8` | 大厅与菜单物品槽位（0-based） |
| `rtp.radius` / `min-distance` / `relaxed-distance` | `24362` / `1000` / `700` | 随机传送半径与安全距离 |
| `rtp.biome-blacklist` | 海洋、平原、洞穴等 | 禁止落点的群系 |
| `supply.interval-minutes` / `min-items` / `max-items` | `20` / `2` / `4` | 补给间隔与掉落数量 |
| `supply.residence-seconds` | `30` | 驻留发奖时间 |
| `worlds.match` / `nether` / `end` | `match` / `match_nether` / `match_the_end` | 比赛三世界名 |
| `teleport-location` / `waiting-location` | 大厅 `world` / 等待区 | 由 `/sr setlocation`、`/sr setw` 写入 |
| `database.type` | `sqlite` | `sqlite` 或 `mysql`；**变更需重启服务器** |
| `database.sqlite.file` | `speedrunmatch.db` | SQLite 文件 |
| `database.mysql.*` | `localhost:3306` | MySQL 连接、池大小与额外 `properties` |

所有非法/缺失配置项会回退到默认值并在控制台告警。`/sr reload` 不会重连数据库。

## 命令与权限

命令：`/speedrun`，别名 `/sr`。

| 命令 | 权限 | 说明 |
| --- | --- | --- |
| `/sr reload` | `speedrunmatch.admin` | 重载 `config.yml`、`lang.yml` 与比赛设置 |
| `/sr setlocation` | `speedrunmatch.admin` | 把当前位置写入大厅 `teleport-location` |
| `/sr setw` | `speedrunmatch.admin` | 把当前位置写入等待区 `waiting-location` |
| `/sr leave` | `speedrunmatch.play` | 离开队列/比赛/观战，返回大厅 |
| `/sr team accept\|deny <玩家>` | `speedrunmatch.play` | 接受/拒绝组队邀请 |

权限：`speedrunmatch.admin`（默认 `op`）、`speedrunmatch.play`（默认 `true`）。

聊天：消息以 `!`、`@`、`！` 开头为全局频道（前缀发送时会去掉），否则按当前状态发送到队伍/状态频道。

## 项目结构

```text
src/main/kotlin/com/luminolcraft/speedRunMatch/
├── Main.kt                  # 插件入口与组件装配、优雅关闭顺序
├── config/                  # Settings（config.yml 校验与回退）、Lang（lang.yml）
├── schedule/                # Scheduler：Folia global/region/entity/async 调度封装
├── data/                    # Database、DatabaseConfig、StatsRepository、PlayerStats
├── world/                   # WorldManager：三世界创建、同种子重建
├── game/                    # MatchPhase、MatchManager、PlayerManager、Countdown、结算
├── team/                    # PartyManager（邀请）、TeamManager、TeamBalancer（分队算法）
├── rtp/                     # RtpEngine：候选计算与安全校验
├── supply/                  # SupplyManager、SupplyGeometry：补给空投
├── chat/                    # ChatManager：状态隔离与 MiniMessage 渲染
├── item/                    # LobbyItems、StatsMenu
├── event/                   # Player/Chat/Entity/Inventory/World 监听器
├── command/                 # SpeedRunCommand（TabExecutor）
└── ...
src/test/kotlin/...          # JUnit 5 单元测试（纯逻辑，不起服务端）
```

## 开发说明

- 详细设计与验收标准见 [PLAN.md](PLAN.md)。
- 代理 Agent 协作约定见 [AGENTS.md](AGENTS.md)。
- 约定：配置键与枚举值用英文，默认玩家可见文案用中文；单处使用的逻辑直接内联，仅在复用、需要测试或显著降低嵌套时抽函数；调度一律走 `Scheduler`，禁止 `BukkitScheduler`。

## 许可证

保留一切权利。
