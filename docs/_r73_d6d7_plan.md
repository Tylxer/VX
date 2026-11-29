# R73 D6/D7 未闭环缺口 · 只读取证与可执行方案

> 性质：**只读取证 / 方案设计**。本轮未落码、未装机、未碰设备、未改开关、未跑 gradle。
> 输入：`docs/当前状态.md` §二 D6/D7 原文（:200-201）；证据口径 = 源码实证行号 + 已落盘取证文档。
> 生成：2026-11-29。完成度标记见每节末 `[DONE Qn]`。

## Q1 现状裁决（逐条核对：开放 / 已闭环不要重做）

> 裁决基准日 2026-11-29。行号均为**当前源码**（历史文档行号已漂移：旧记 `nativeStatus`:1408 实为 `:2860`、旧记 `currentChatTalker`:828 实为 `:1848`、旧记 `snapshotOf`:665 实为 `:1443`）。

### D6 R73 观测盲区

| 子缺口 | 状态 | 证据 |
|---|---|---|
| `nativeStatus` 未接 g0 缓存字段 | **开放（真缺口 1）** | `ForceForward.kt:2860-2863` 只报 `nativeInjectedOk/itemId/group/order/icon`；g0 状态源 `g0RefHooksMounted`:380、`hooked`:733-748、`cachedG0Ref/cachedG0At`:727-728、`cachedRef()`:1708-1718、`msgRefFromH9` 七字段:1683-1699 全未接。台账 `:4985` 明确「如需后续排障可补」 |
| `FF g0-ref mounted` 首挂日志被环形缓冲冲掉 + 幂等后不再打 | **开放（观测盲区，非功能缺陷）** | `:710` `compareAndSet` 幂等 ⇒ `:748` 仅首挂打一次；`LogX.kt:22 MAX_LINES=5000`、`:83-85` 写满清空重来（环形覆盖）。台账 `:4985` |
| 判据靠「修复前必失败 vs 修复后 4/4 added + 成功发送」强对比 | **部分缓解，仍开放** | 已有 `:1753/:1758/:1763` `FF ref src=cached/frozen/view msgId=… kind=…`、`:863` `FF NATIVE added`、`:1275` `FF forward clicked`，但同样受环形缓冲限制，未形成「随时可回读」判据 |

### D7 R73 P2 加固

| 子缺口 | 状态 | 证据 |
|---|---|---|
| 慢选 P2 用 msgId 比对防发错消息（台账 A 方案） | **未实现（开放，但风险已被上位机制压低）** | 台账 `:4960` 仅记为备选 A 方案；`onForwardClick`:1272-1281 无 msgId 比对。替代机制已到位：`resolveRefForBurst`:1735-1767 按 `cached(g0)>frozen>view` 取源且每次打 `FF ref src=… msgId=…`；L6 `snapshotNow`:1283 已用 `staleViewForProbe`（慢选 SKIP 已闭环）。残余仅 `src=view` 路径 |
| `currentChatTalker()` 恒空 | **开放（源码层）** | `:1848-1852` 读 `HostContext.activity().intent["Chat_User"]`；`ChatOpenProbe.kt:19-23`/`:100-132` 实证 `Chat_User` 在 Fragment 内部对象 3~4 层深 |
| → `sourceChat` 为空 | **开放，但只影响诊断** | `snapshotOf`:1507、`probe pick`:2832、`FF forward clicked chat=`:1277；不影响发送链路 |
| → 选人器排除集为空（原表述「可能转发回原聊天」） | **已闭环且是用户拍板行为——不要重做** | `:1867-1875` `exclude=emptySet<String>()` + KDoc `:1861-1865`；台账 `:6562-6572` 用户拍板「所有会话都允许转回自己」，真机 20:52 选人器出现「文件传输助手」、20:54 选中真到达。**恢复排除 = 倒退** |
| `refreshFriendNames()`「三列全空跳过该行」 | **开放（P2 可选，非阻断）** | `ContactSqlSource.kt:353-362` 无条件写回；`_r73_picker_name_review.md:22`/`:37-40` 标 P2 可选加固；R73-t 30s 节流已闭环（`:288-297`/`:377`） |

### 已闭环项清单（明确不要重做）

- 慢选 >10s 快照退化 SKIP → `staleViewForProbe`（台账 `:4953-4959`）
- g0 菜单权威源上位、`cached(g0)>frozen>view`、坐标法下线（当前状态.md `:167`/`:203`；源码 `:1750-1755`）
- g0 P1 幂等 `ok==0` 回滚 + `will retry` 日志（源码 `:743-747`；台账 `:4981-4982`）
- `exclude` 恒空（R81，2026-11-28；台账 `:6562-6572`）
- `refreshFriendNames` 30s 节流且 `written>0` 才推进时间戳（`:288-297`/`:377`）
- `MicroxFwdProbe.kt`/`MenuClickProbe.kt` 及相关接线已回退（当前状态.md `:202`；§三 `:207`）

**真正开放项收敛为 4 条**：D6-a `nativeStatus` 接 g0 字段；D6-b 首挂日志抗冲掉；D7-a msgId 强比对（可选）；D7-b 三列全空跳过（可选）。`currentChatTalker` 取真值**只用于诊断**，不得接回 `exclude`。

[DONE Q1]

## Q2 D6 观测方案（nativeStatus 接 g0 字段 + 首挂日志抗环形缓冲）

### 2.1 字段来源（全部源码实证，禁用推断字段）

| 接入字段 | 来源行号 | 实证说明 |
|---|---|---|
| `g0Mounted` | `ForceForward.kt:380`（`g0RefHooksMounted:AtomicBoolean`）、`:710` `compareAndSet` | 幂等标志 = 是否曾成功进入挂载；`ok==0` 已能回滚（`:743-747`） |
| `g0Hooked` / `g0Classes` | `:733` `var ok=0`、`:737` `ok += hookAll(...)`、`:748` 日志 `classes=${G0_HOST_CLASSES.size} hooked=$ok` | 成功挂上的 g0 钩子数 / 应挂总数（134，台账 `:4975`）⇒ **判 hooked=0 还是 134/134 的核心** |
| `g0CachedAgeMs` | `:727-728`（`cachedG0Ref=WeakReference(h9); cachedG0At=now`）、`:1712-1713` 读回、`:1716` 时效校验 | 距最近一次 g0 缓存写入的毫秒数；小值 ⇒ 本次长按权威源已命中 |
| `g0RefKind` / `g0RefMsgId` | `:1708-1718` `cachedRef()` → `:1683-1699` `msgRefFromH9`：`getMsgId`/`getType`→`kindOf`/`getContent`/`field_imgPath`/`field_talker`/`field_msgSvrId` | 与门禁/快照**同一取源函数**，字段逐字一致（g0 复核 §四已证）；只读反射，探针调用无副作用 |

> 不接 `src=cached/frozen/view`：`resolveRefForBurst`:1735-1767 未保存来源枚举，暴露它要改函数签名/新增字段，收益不抵改动。来源仍由 `FF ref src=…`（`:1753/:1758/:1763`）实时日志看。

### 2.2 首挂日志抗冲掉 —— 唯一推荐：**探针主动查询（扩展 `nativeStatus` + 内存计数累计）**

**规格（最小改动）**
1. `:380` 附近新增 `private val g0HookedCount = AtomicInteger(0)`；
2. `:737` `ok += hookAll(...)` 之后 `g0HookedCount.set(ok)`（与 `:748` 日志同源同值，不另算）；
3. `:2860-2863` `nativeStatus()` 末尾追加：`g0Mounted=$… g0Hooked=$…/${G0_HOST_CLASSES.size} g0CachedAgeMs=$… g0RefKind=$… g0RefMsgId=$…`（`cachedRef()` 现算取字段，取不到留 `NA`/`0`）。

**通道已存在、零新增接线**：`nativeStatus()` 已被 `probe("stat")`:2811 调用，`op=forward sub=stat` 是既有回读口（台账 `:4984` 已用），无需改 `EntryReceiver`、无需新增 hook、无需新增文件。

**为什么唯一选它（其余方案逐一否决）**
- **持久化 Kv**：要在主线程 mount 回调（已有百毫秒级开销，g0 复核 §2.1）里加写盘，扩大 ANR 面；且需新增 Kv 读写点与清理逻辑。stat 已能随时回读同一内存真值，Kv 属重复建设 ⇒ 否。
- **去掉幂等、每次长按都打 mounted 日志**：会重复挂 134 个 hook，直接破坏 `:710` 的幂等保护 ⇒ 否。
- **调大 `LogX.MAX_LINES`（`LogX.kt:22`）或全量日志落盘**：全局影响所有日志、内存/IO 成本上升，且与 CLAUDE.md §二「日志必须 `dev.py q` 过滤」的省 token 纪律相悖 ⇒ 否。
- **只靠 `FF g0-ref mounted` 首挂日志**：环形缓冲 `:83-85` 必然冲掉、幂等 `:710` 后永不重打 ⇒ 正是本缺口本身，不能作判据。

**核心理由**：日志是**历史快照**（会被冲掉），内存状态是**当前真值**；`stat` 把真值变成**随时可回读事实**，判据不再依赖某一次日志是否幸存。

### 2.3 判据（必须对着用户可见事实 / 可回读事实）

- **用户可见事实（主判据，不可省）**：长按最新一条 → 菜单出「转发（模块）」→ 点击 → 选人器列出目标 → 选中后消息真到达（台账 `:4984` 的 4/4 added + 成功发送）。
- **可回读事实（辅助，随时查）**：`op=forward sub=stat` ⇒ `nativeInjectedOk=true g0Mounted=true g0Hooked=134/134 g0CachedAgeMs=<小> g0RefKind=TEXT g0RefMsgId=<长按那条>`。
- **实时事实（可选）**：现场抓 `FF ref src=cached msgId=… kind=…`（`:1753`）确认权威源命中。
- **`FF g0-ref mounted` 缺失不算 FAIL**：保留为「曾挂载」旁证；`g0Hooked=0/134` 才是 FAIL（且先按已闭环的 `ok==0` 回滚重试，见 `:743-747`，不直接退方案）。

### 2.4 单测与变异（离线可做）

- 在 `R73LatestMsgFixTest.kt`（现 13 例）加源码断言：`nativeStatus()` 含 `g0Mounted=`/`g0Hooked=`/`g0CachedAgeMs=` 字面量、`:748` mounted 日志仍在、`g0HookedCount.set(ok)` 存在。
- 纯逻辑复刻：`g0Hooked=0` 时 stat 仍报 `0/134`（不隐藏失败）、`cachedRef()` 取不到时字段留 `NA/0` 而非伪造。
- 变异验证（先确认有语义）：删 `g0Hooked` 字段 ⇒ 源码断言变红；把计数写死 `134` ⇒ 逻辑复刻红。

[DONE Q2]

## Q3 D7 sourceChat 加固（Fragment 对象图取 talker + 排除集冲突裁决）

### 3.1 取真值的技术评估（静态可定：可行）

`ChatOpenProbe.kt:100-132 chatUserOf(root)` 是成熟做法：以 `ChattingUIFragment` 为根，沿 `declaredFields` 走对象图（深度 ≤5、budget 500、`IdentityHashMap` 防环、跳过 `java.*`），遇 `Intent` 取 `getStringExtra("Chat_User")`，`?: "?"` 兜底。`ChatOpenProbe.kt:19-23`/`:35-48` 已实证：聊天页是挂在 LauncherUI 上的 Fragment，会话 Intent 在内部对象 3~4 层深，`hook Fragment.performResume` + 类名过滤可拿到该 Fragment。

移植到 `ForceForward.currentChatTalker()`:1848-1852 最小路径：
- **方案 A（推荐，若真要做）**：新增 `installChatUserHook()`，hook `androidx.fragment.app.Fragment.performResume` after，过滤 `frag.javaClass.name == "com.tencent.mm.ui.chatting.ChattingUIFragment"`（`ChatOpenProbe.kt:36-47` 同款），调对象图取 `Chat_User` 写入 `@Volatile cachedChatUser`；`currentChatTalker()` 改为**只读缓存**（零点击时延、零反射）。与 g0 延迟挂载同构：一次 hook + 状态缓存。
- 方案 B（否决）：在 `currentChatTalker()` 里从 Activity 实时遍历对象图找 Fragment —— 每次点击都做深度反射、深度不可控，且 Activity 是 LauncherUI 未必直挂带 `Chat_User` 的 Intent；开销与命中率都差。
- 方案 C（否决）：直接复用 `ChatOpenProbe.chatUserOf`（private，需改可见性 + ForceForward 依赖 probe 包）= 跨 2 文件改动，只为诊断不值当。

### 3.2 冲突裁决（最重要）：**「排除当前会话」与「允许转发回原聊天」直接冲突，且用户已拍板后者**

| 事实 | 证据 | 含义 |
|---|---|---|
| `exclude` 已恒为 `emptySet<String>()` | `ForceForward.kt:1867-1875` + KDoc `:1861-1865`（2026-11-28） | 当前生产行为 = 允许转回任意原聊天 |
| 用户明确拍板「所有会话都允许转回自己」 | 台账 `:6562-6572`；真机 20:52 选人器出现「文件传输助手」、20:54 选中后消息真到达 | 这是**产品决定**，不是遗漏 |
| `currentChatTalker()` 恒空时 `sourceChat` 为空 | `:1507`/`:1868` | 现仅影响 `FF picker open … source=` 日志（`:1870`）与 `probe pick`（`:2832`），**不影响发送链路** |

**处置（不倒退）**：
1. **禁止**把取到的真值接回 `exclude`。恢复排除 = 撤销用户拍板 = R81 回退，判 **NO-GO**。
2. 真值的**唯一合法用途是诊断**：`FF picker open exclude=none source=<真值>`（`:1870`）与可选 `stat` 增 `chat=<真值>`；筛选行为一字不动。
3. `ForwardLogic.pickerFriends/resolveTargets` 的 `exclude` 纯函数语义与单测（`excludeDropsListedTargets`/`fileHelperResolve`）**保留不动**——只是生产入口不传它。将来若用户改主意，一行切回即可，但**当前不切**。
4. 反向判据（每次相关改动后必跑）：从「文件传输助手」会话转发，选人器**必须**仍能选到「文件传输助手」并成功发送；若消失 = 倒退，立即停。

### 3.3 静态无法定的部分 —— 真机须补的探针行（仅当决定做方案 A）

1. 打开昵称「路过人间」会话，抓 `CHATOPEN user=<值>`（`ChatOpenProbe.kt:41`）：确认对象图真取到 `Chat_User` 而非 `?`；无此行 ⇒ `performResume` hook 未挂上。
2. 抓 `CHATOPEN cand:`（`:59-92`）：确认带 `Intent` 的候选路径在 ≤5 层 / budget 500 内（900 字符上限可能截断）。
3. 从会话 A 长按 → 切到会话 B → 点转发，看 `FF picker open exclude=none source=<A 还是 B>`：确认缓存随会话切换更新（防取到上一会话 talker）。
4. 冷启首次打开会话看 `source=` 是否为空：确认 `performResume` 在冷启首会话是否触发。
5. 必做反向（见 3.2-4）：「文件传输助手」会话转发仍能选回自己并发送。

### 3.4 本项 go/no-go

- **接真值用于恢复排除：NO-GO**（与用户拍板冲突，倒退 R81）。
- **接真值仅用于诊断：条件 GO，优先级 P2**——须先有 3.3-1~4 真机证据证明稳定取到真值，否则新增 hook 面不值当。
- **本轮建议默认：不改 `currentChatTalker()`**；D6 的 `nativeStatus` 观测已足以支撑排障，`source=` 留空仅影响日志可读性，不影响功能。

[DONE Q3]

## Q4 D7 慢选 msgId + refreshFriendNames（闭环核对 + go/no-go）

### 4.1 msgId 比对核对：**未实现（开放），但已有三层替代机制；默认 no-go**

- **确未实现**：`onForwardClick`:1272-1281 只做 `snapshotNow()` → `openTargetPicker()`，没有「长按记 msgId / 点击比对」的 A 方案（台账 `:4960` 原文「若错发按 A 方案修」= 条件触发的备选，不是待办）。
- **已有三层替代机制**：
  1. L6 慢选 SKIP 已闭环：`snapshotNow`:1283 走 `staleViewForProbe()`（忽略 10s TTL），台账 `:4953-4959`；
  2. 冻结 ref：`resolveRefForBurst`:1741-1760 优先 `cachedRef(g0)`，其次 `frozen`（长按当刻 `burstFrozenRef`）；
  3. 每次取源打 `FF ref src=cached|frozen|view msgId=… kind=…`（`:1753/:1758/:1763`）——台账 `:4960` 要求的「补 msgId/svrId 日志」**已落地**，可直接核对发出的内容=长按那条。
- **残余风险仅在 `src=view` 兜底分支**（`:1761-1766`）：cached/frozen 都失败时 `msgRefOf` 按 position→getItem 取 h9，View 回收重绑可能拿错（台账 `:4960` P2）。正常路径 g0 命中（真机 `FF ref src=cached msgId=19733550 kind=IMAGE`、台账 `:4984` 4/4 added）不经过它。

**⚠️ 不能照搬 A 方案的字面**：若以「冻结 msgId」为准去校验并覆盖 `cachedRef`，会**推翻 g0 菜单权威源上位裁决**（`cached>frozen>view`，当前状态.md `:167`/`:203`；R73-image 冻结/坐标法已被真机证伪）——那是倒退。

**go/no-go**：
- **默认 NO-GO**（不主动落码）：现有机制已把风险压到窄兜底路径，且台账定为「若错发才按 A 方案修」。
- **条件 GO 规格（仅当真机实证「慢选后发出的内容≠长按那条」）**：只在 `resolveRefForBurst` 的 `view` 兜底分支（`:1761-1766`）加：`if (frozenRef != null && fresh?.msgId != frozenRef.msgId) { LogX.w("FF ref mismatch frozen=… view=…"); return null }`（SKIP 比错发安全）；**绝不动 cached/frozen 分支**。
- 真机补探针行：慢选 >10s 点我方格子 → 抓 `FF ref src=… msgId=…`（`:1753/1758/1763`）与用户肉眼确认发出内容；出现 `src=view` 且 msgId 不符才触发上述修复。
- 单测/变异：纯逻辑复刻锁「只在 view 分支比对」+ 源码断言锁 `:1761` 之后存在 mismatch 判断；变异把判断挪到 cached 分支 ⇒ 断言红。

### 4.2 `refreshFriendNames()`「三列全空跳过该行」：GO（低优先 P2 可选加固）

**收益**（`_r73_picker_name_review.md:37-40`）：`ContactSqlSource.kt:345-347` `textAt()` 把「列下标 <0」与「`getString` 瞬时反射失败」都折叠成 `""`，而 `:353-362` 无条件写回 + `upsertFriends CONFLICT_REPLACE` 整行替换 ⇒ 一次瞬时失败可把好友昵称写空。加守卫可同时消掉「瞬时失败写空」和「跨版本列缺失」两个尾部风险，成本一行。

**副作用评估（会不会漏掉合法好友）**：复核 `:28-35` 已论证不会——
- 三列来源同一（本地缓存三列也都来自 rcontact 的同名列，`Anchors848.kt:39-42`/`ContactSqlSource.kt:419-424`/`ChatroomSource.kt:383-392`），「本地有有效名而 rcontact 全空」在真实数据里不出现；
- 部分列空时 `Friend.displayName` 兜底链仍在（`Friend.kt:19-23`：备注 > 昵称 > 微信号 > wxid）；
- 唯一文档记载的三列全空类是无名群，其缓存侧展示本就是兜底群号，刷新不引入新退化。

**更稳的判据（推荐，优于无条件跳过全空行）**：不写「三列全空就 `continue`」，而写**「新值三列全空 && 本地旧值 `displayName` 非空 ⇒ 跳过该行」**。理由：直接对准真实风险「用空覆盖非空」，不引入「全空 = 坏行」这个不总成立的假设；对合法全空行（旧值也空）仍照常写回，不冻结状态。两种判据在真机数据上几乎等价，但此版本语义更可解释、可单测。

**落地规格**：`ContactSqlSource.kt:353-362` 组装 `Friend` 前加上述判断（需按 wxid 取本地旧 `Friend` 的 `displayName`，`:311-312` 的 `typeByWxid` 已有 wxid→type 映射，可扩展为 wxid→Friend）；单测 `R73PickerNameRefreshTest.kt` 加源码断言 + 纯逻辑用例「新全空 + 旧有名 ⇒ 跳过」「新全空 + 旧也空 ⇒ 照写」「部分列空 ⇒ 照写」；变异：删守卫 ⇒ 源码断言红。

**go/no-go**：**GO，但不得优先于 D6**（复核明确「不作为打回条件、非阻断」，当前功能无 P0/P1）；一行加固 + 单测即可，无需真机前置（真机只需确认选人器昵称仍正确，复用 R73-t 既有判据）。

[DONE Q4]

## Q5 总规格 + go/no-go（最小改动面 / 分包 / 变异 / 三档红线 / 离线与真机分界）

### 5.1 最小改动面（按文件）

| 优先级 | 文件 | 改动点 | 新增探针 / 单测 |
|---|---|---|---|
| **P0 建议本轮做**（D6） | `wxgroup/app/src/main/java/com/lx/wxgroup/feature/ForceForward.kt` | `:380` 附近新增 `g0HookedCount:AtomicInteger`；`:737` 后 `g0HookedCount.set(ok)`；`:2860-2863` `nativeStatus()` 追加 5 字段；`:748` mounted 日志**保留不动** | 无新增探针（复用 `probe("stat")`:2811 / `op=forward sub=stat`） |
| 同上 | `wxgroup/app/src/test/java/com/lx/wxgroup/feature/R73LatestMsgFixTest.kt`（现 13 例） | — | 加 3 源码断言 + 2 纯逻辑复刻（见 Q2.4） |
| **P2 可选**（D7-b） | `wxgroup/app/src/main/java/com/lx/wxgroup/core/ContactSqlSource.kt` | `:353-362` 加「新三列全空 && 旧 `displayName` 非空 ⇒ 跳过」守卫 | 无新增探针 |
| 同上 | `wxgroup/app/src/test/java/com/lx/wxgroup/feature/R73PickerNameRefreshTest.kt`（现 15 例） | — | 加源码断言 + 3 纯逻辑用例（见 Q4.2） |
| **条件触发**（D7-a） | `ForceForward.kt` | `:1761-1766` 仅 view 分支加 mismatch→SKIP | 源码断言 + 纯逻辑复刻（见 Q4.1） |
| **不做** | `currentChatTalker()`:1848-1852 / `ChatOpenProbe.kt` | 诊断用途、条件 GO 且优先级最低；本轮不改 | — |
| **禁止** | `exclude`（`:1869`）、日志缓冲、`LogX.kt`、既有文档/台账 | 恢复排除 = 倒退 R81；Kv/扩缓冲 = 重复建设/全局副作用 | — |

### 5.2 分包下限判定（按 CLAUDE.md §四①，看改动面不看 diff 非空）

- **只做 D6**：改动面 = **1 个独立功能文件**（`ForceForward.kt`；单测文件不计功能文件）⇒ **0 个实现 lane 合法**，须在台账备注写明「单一功能文件」。
- **D6 + D7-b 合并**：改动面 = **2 个独立功能文件**（`ForceForward.kt` + `ContactSqlSource.kt`）⇒ **≥1 个实现 lane**。
- **复核 lane 与实现 lane 分开计数**（§四①）；档位按被审改动性质：接线/单测 ⇒ Flash，Hook/反射/异步/并发 ⇒ Pro（§四②）。
- ⚠️ **Pro 类活不许主会话自己做**（判据设计 / 根因推理 / Hook 链路推导）：本方案文档即判据设计产出，采纳后须按 §四② 由 Pro 子代理执行或登记降档三件套；主会话只能做 Flash/Lite 行（接线 / 按现成判据写代码 / 单测 / 文档 / 汇总）。
- 派发前须**先记台账后派**（§四③）。

### 5.3 变异验证设计（每条先确认有语义）

| # | 变异 | 预期变红的锁 | 语义确认（为何不是无意义变异） |
|---|---|---|---|
| M1 | 删 `nativeStatus()` 的 `g0Hooked=` 字段 | 源码断言 | 观测字段消失 ⇒ 排障退回盲区，有语义 |
| M2 | `g0HookedCount.set(ok)` 改写成死值 `134` | 逻辑复刻「ok=0 报 0/134」 | 掩盖挂载失败（ok=0 仍报满），与 g0 P1 教训一致，有语义 |
| M3 | 删 `:748` `FF g0-ref mounted` 日志 | 源码断言 | 旁证消失，有语义（虽非主判据） |
| M4 | 删 D7-b 守卫 | 源码断言 + 纯逻辑「写空」用例 | 用空覆盖非空回归，有语义 |
| M5 | 把 D7-a mismatch 判断挪到 cached 分支 | 源码断言 | 误杀 g0 权威源 ⇒ 倒退上位裁决，有语义 |

### 5.4 三档红线（执行者必须遵守）

- **进入边界**：全程只读。禁止修改 `wxgroup/app/src/main/**` 任何源码（方案阶段）、禁止改单测、禁止改写任何既有文档（含 `当前状态.md`/台账）、禁止执行任何 adb 命令、禁止装机、禁止改开关/配置、禁止跑 gradle。唯一允许写入 `docs/_r73_d6d7_plan.md`。
- **返回边界**：只交付方案文档；不得自行落码、不得自称已真机验证、不得把 `[推断]` 升格为 `[实证]`。
- **复位边界**：不触碰任何开关或设备状态；读取过程中若修改临时文件必须还原（本轮未创建/修改任何临时文件）。

### 5.5 离线可做 vs 必须真机

- **离线可做**：D6 字段接线 + 计数 + 单测 + M1~M3 变异；D7-b 守卫 + 单测 + M4 变异；分包/档位判定；本方案文档。
- **必须真机**：
  1. D6 验收：长按最新一条 → 4/4 `FF NATIVE added` + 选中后消息真到达（用户可见事实）；`op=forward sub=stat` 回读 `g0Mounted=true g0Hooked=134/134 g0CachedAgeMs=<小> g0RefMsgId=<长按那条>`（可回读事实）。
  2. D7-a 触发条件：慢选 >10s 点我方格子 → 抓 `FF ref src=… msgId=…`（`:1753/1758/1763`）+ 用户肉眼确认发出内容=长按那条；出现 `src=view` 且 msgId 不符才动代码。
  3. D7-b：选人器昵称仍正确（复用 R73-t 判据，无需新探针）。
  4. **反倒退对照**：从「文件传输助手」会话转发，选人器**必须**仍能选到「文件传输助手」并成功发送（台账 `:6570-6572`）。
  5. 装包前交叉复核（§四⑥）：`git diff` 交第二视角 + 顺带核 ①分包下限 ⑦Pro 类活归属。

### 5.6 整体 go/no-go

- **GO（出方案 / 本轮交付）**：Q1 已裁 6 项「不要重做」，开放项收敛为 4 条。
- **D6（nativeStatus 接 g0 字段 + 计数 + 单测）**：**GO，建议本轮做**。零新增 hook/文件、零设备依赖，判据从「强对比」升级为「随时可回读事实」，收益/成本比最高。
- **D7-b（三列全空守卫）**：**GO，低优先**，可与 D6 合并为 2 功能文件（触发 ≥1 lane）。
- **D7-a（msgId 强比对）**：**NO-GO（默认）**，仅真机实证发错后条件触发，且只能在 view 分支做。
- **`currentChatTalker` 接真值**：恢复排除 **NO-GO**；仅诊断用途条件 GO、优先级最低。
- **整体 NO-GO 条件**：若把「恢复 `exclude`」或「以冻结 msgId 覆盖 g0 权威源」列入本轮 ⇒ 判 NO-GO（均与已闭环的用户拍板/上位裁决倒退）。

[DONE Q5]

[DONE ALL]
