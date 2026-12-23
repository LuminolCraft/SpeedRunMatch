# AGENTS.md

Instructions for AI agents (and new contributors) working in this repository.

## Project overview

SpeedRunMatch is a Kotlin single-server "speedrun match" plugin for Folia/Luminol (Paper 26.3 API).
Players queue in a lobby, get random-teleported into a three-world same-seed map, and the team that
kills the Ender Dragon wins. Results are persisted to SQLite/MySQL.

- Entry point: `src/main/kotlin/com/luminolcraft/speedRunMatch/Main.kt`
- Plugin metadata: `src/main/resources/plugin.yml` (`depend: [Worlds]`, `folia-supported: true`)
- Full design doc and acceptance criteria: `PLAN.md` (Chinese; treat it as the spec)

## Build and test

```bash
./gradlew build     # Windows: gradlew build  -> build/libs/SpeedRunMatch-<version>-all.jar
./gradlew test      # JUnit 5 unit tests
```

- Toolchain: Kotlin 2.5, JVM 25, Gradle 9.9.3 wrapper, Shadow 9.x.
- Verify changes with `./gradlew test`; run `./gradlew build` when build files, resources, or
  packaging change. Tests are pure logic and do not start a server.
- Do not commit build output (`build/`), `.gradle/`, `.idea/`, or `*.iml` (already gitignored).

## Architecture

`Main.onEnable()` wires components in dependency order; keep that order when adding components.
`Main.onDisable()` has a strict shutdown order — do not reorder it:

1. `matchManager.shutdown()` — cancel owned Folia tasks (Folia only auto-cancels global/async).
2. `statsRepository.awaitPending(5000)` — flush in-flight DB writes before cancelling tasks.
3. `scheduler.cancelAll()`.
4. `database.close()`.

Package layout:

| Package | Responsibility |
| --- | --- |
| `config` | `Settings` (config.yml validation + fallback), `Lang` (lang.yml, MiniMessage) |
| `schedule` | `Scheduler` — the only place allowed to touch Folia schedulers |
| `data` | `Database`, `DatabaseConfig`, `StatsRepository`, `PlayerStats` |
| `world` | `WorldManager` — create/regenerate the three match worlds with one seed |
| `game` | `MatchPhase`, `MatchManager` (state machine), `PlayerManager`, `Countdown`, settlement |
| `team` | `PartyManager` (invites), `TeamManager`, `TeamBalancer` (team assignment) |
| `rtp` | `RtpEngine` — random-teleport candidate search and safety checks |
| `supply` | `SupplyManager`, `SupplyGeometry` — timed supply drops |
| `chat` | `ChatManager` — state-scoped chat audiences, MiniMessage rendering |
| `item` | `LobbyItems`, `StatsMenu` |
| `event` | Bukkit/Folia listeners (`PlayerListener`, `ChatListener`, `EntityListener`, `InventoryListener`, `WorldListener`) |
| `command` | `SpeedRunCommand` (`/speedrun`, alias `/sr`) |

Match phases: `PREPARING → IDLE → WAITING → STARTING → GAMING → ENDING`. Any feature touching match
state must go through `MatchManager`, not listeners directly.

## Rules

- **Folia only.** Never call `BukkitScheduler`, `Runnable`-based `scheduleSyncDelayedTask`, or block a
  region thread. Use `Scheduler` (`global` / `region` / `entity` / `async`). Cross-thread player/world
  access must hop to the right scheduler first.
- **MiniMessage everywhere.** Player-visible strings come from `lang.yml` (`Lang`), config values that
  are rendered (team names/colors) are MiniMessage. No legacy `§` color codes, no raw `String` concatenation
  for components; use `Placeholder`/`TagResolver`.
- **Defaults**: config keys and enum values are English; default player-visible text is Chinese.
- **Config robustness.** Every new config key needs a default, a validation range, a fallback with a
  console warning, and a comment. Missing/invalid values must never crash or block a match.
- **No `BukkitScheduler`, no NMS.** Use Paper/Folia API only; `folia-api` and `worlds` are `compileOnly`.
- **Database.** SQL lives in `StatsRepository`; table/column names are validated by pattern. Changing
  `database.type` requires a restart (`/sr reload` must not reconnect). SQLite JDBC is intentionally
  NOT relocated (JNI native class names); HikariCP and MySQL driver are relocated under
  `com.luminolcraft.speedRunMatch.shaded.*`.
- **Shutdown-safe tasks.** Any scheduled task the plugin owns must be cancellable and registered for
  cancellation in `shutdown()`; in-flight DB writes must be awaitable.
- **Positive tick delays.** Folia scheduling `delayTicks` / `periodTicks` must be `> 0`; never pass `0`
  or a negative value. Use `1L` when immediate execution is intended. `Scheduler`'s wrappers already
  clamp `<= 0` to `1L`.

## Code style

- Follow existing patterns; keep changes focused and avoid opportunistic refactoring.
- Inline logic used in a single place. Extract a function only for reuse, testability, or a clear
  reduction in nesting.
- Prefer plain data classes and explicit types; avoid new dependencies unless genuinely needed.
- Keep Chinese KDoc/`/** */` comments where they explain non-obvious timing, threading, or
  idempotency constraints (existing code does this).
- Test proportionally to risk: pure logic (balancing, countdown, geometry, settlement, config parsing,
  chat audience rules) belongs in `src/test/kotlin`; server-dependent behavior is verified manually
  against `PLAN.md`'s DevServer acceptance checklist.

## Verification checklist for changes

1. `./gradlew test` passes.
2. `./gradlew build` produces `build/libs/SpeedRunMatch-<version>-all.jar` when packaging is touched.
3. No new direct scheduler calls outside `schedule/`.
4. New user-facing text has both an English config key and a Chinese default in `lang.yml`.
5. Re-read `PLAN.md` sections relevant to the change before deviating from the spec; if the spec is
   ambiguous or a trade-off is required, ask the user instead of guessing.
