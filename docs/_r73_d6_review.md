# R73 D6 装机前只读交叉复核

> 性质：**只读复核**。不改任何源码/文档/台账/开关/配置，不跑 gradle，不碰 adb，不装机。
> 唯一允许写入：本文件 `docs/_r73_d6_review.md`。
> 输入：`docs/_r73_d6d7_plan.md` Q2/Q5 + `CLAUDE.md` §四①②⑥ + 主会话提供的完整 git diff。
> 判据：用户拍板本轮只做 D6（观测盲区），D7-a / D7-b / 恢复 exclude 一律不做。
> 生成：2026-11-29。逐项证据落盘标记 `[DONE Vn]`。

## V1 字段真值（5 个 g0 字段是否同源真值，无伪造/写死）

**判：PASS。** 逐字段核对（行号=当前源码实证）：

| 字段 | stat 出口 | 真值来源 | 与 Q2.1 是否一致 |
|---|---|---|---|
| `g0Mounted` | `ForceForward.kt:2883` `g0RefHooksMounted.get()` | `:380` `AtomicBoolean(false)`；`:716` `compareAndSet(false,true)` 首次进入；`:720/:751/:757` 三处复位 | ✅ 幂等标志同源 |
| `g0Hooked` | `:2884` `g0HookedCount.get()/${G0_HOST_CLASSES.size}` | `:386` `AtomicInteger(0)`；`:744` `set(ok)`；`ok` 来自 `:743` `ok += hookAll(...)`；分母 `:269` 真实宿主类清单 | ✅ `ok` 同源 |
| `g0CachedAgeMs` | `:2878-2879` `age` | `:2876` `synchronized(pressLock){ cachedG0At }`；写入点 `:377/:734` | ✅ `cachedG0At` 同源 |
| `g0RefKind` | `:2885` `ref?.kind ?: "NA"` | `:2875` `runCatching { cachedRef() }` → `:1715-1725` → `:1690` `msgRefFromH9`（与门禁/快照同一取源函数，Q2.1 `:1708-1718`） | ✅ 同源同字段 |
| `g0RefMsgId` | `:2885` `ref?.msgId ?: 0L` | 同上，与 `kind` 取自**同一个** `ref` 对象 | ✅ 同源同字段 |

- 原有 5 字段（`nativeInjectedOk` / `itemId` / `group` / `order` / `icon`）逐字保留，未改语义。
- 无伪造/写死：`kind`/`msgId` 只在 ref 缺失时按方案 Q2.2-3 留 `NA`/`0`（合法兜底，非伪造新鲜度）；`g0Hooked` 分子分母均取真实值；`age` 由真实时间戳算出，不做假。
- 反证：`g0RefKind`/`g0RefMsgId` 若取自别的源，`sub=snap` 的 `snapshotOf` 链与 `FF ref src=` 日志不可能逐字一致（见 V8）。

[DONE V1]

## V2 计数语义（set(ok) 同源同值 / ok==0 回滚完整 / 部分成功不误判）

**判：PASS。** 实证窗口 `:715-759`：

1. **同源同值**：`:743` `ok += hookAll(cls, "g0", cb)` → 紧邻 `:744` `g0HookedCount.set(ok)`，同一循环变量 `ok`；`:755` 首挂日志 `hooked=$ok` 用的也是同一个 `ok`。三者同源同值，无第二套计数。✅
2. **赋值位置正确**：`set(ok)` 位于**每个类的 `runCatching` 内、`hookAll` 之后**（测试 `g0HookedCountTracksOk` 锁住了先后顺序 `:277-278`）。语义：`ok` 是逐类累加的成功钩子数，`set(ok)` 把当前累加真值写入计数。
3. **ok==0 全失败**：`g0HookedCount` 初值 `0`（`:386`），若 134 次 `findClass/hookAll` 全失败，`ok` 始终为 0，`set(ok)` 即便被调用也写 0 ⇒ stat 报 `0/134`，**不会掩盖全失败**。回滚分支 `:750-754` 完整保留：`g0RefHooksMounted.set(false)` + `LogX.w("...will retry...")` + `return`，与方案 Q1「已闭环 P1」逐字一致。✅
4. **部分成功（ok>0）**：`:749` 注释与逻辑明确「哪怕只挂上 1 个也保持 true」；`ok>0` 时不进回滚、不复位标志，`set(ok)` 写入真实部分值（如 `7/134`）⇒ 不误判为满、也不误判为失败。✅
5. **无竞争写**：`g0HookedCount` 只在 `installG0RefHooks()` 单处写，且该方法由 `compareAndSet` 保证单线程进入（`:716`），stat 侧只 `.get()` 读，无写冲突。

- **残留观察（非必修，不构成 NO-GO）**：若某次 `ok>0` 已把计数写成正数、随后因异常走 `:757` 复位标志并「下次重试」，而重试那次全失败（`ok==0`），计数仍停留在上一个正数 ⇒ 可能出现 `g0Mounted=false` 但 `g0Hooked>0` 的短暂不一致。该路径需「先部分成功、后异常、再全失败」三重条件，极窄；且真机判据同时读 `g0Mounted` 与用户可见事实（V8），不会单靠计数误判。建议真机 stat 回读时两者交叉看，不改代码。

[DONE V2]

## V3 零行为变化（无新 hook / 无清缓存 / 无改 gate / 无改 exclude / 无改 D7 / 无改 LogX；首挂日志保留）

**判：PASS。** `git diff`（只读核对，全文仅 3 个 hunk）与 `git diff --stat` 双证：

- 全仓改动面仅 3 文件：`ForceForward.kt`（功能）、`R73LatestMsgFixTest.kt`（单测）、`派发审计台账.md`（台账）。**无 D7 文件**（`ContactSqlSource.kt` / `R73PickerNameRefreshTest.kt` 不在 diff）、**无 `EntryReceiver.kt`**、**无 `LogX.kt`**。
- **无新 hook**：`installG0RefHooks()` 仅新增 1 行计数赋值（`:744`），`G0_HOST_CLASSES` 清单（`:269`）、`compareAndSet`、回调体、`hookAll` 调用均未改；未新增任何 `XposedHelpers.findClass` / `hookAll`。
- **无清缓存**：`cachedG0Ref = null` 仅存在于既有 `:511`（新 burst），本次未增改；`nativeStatus()` 全程只 `.get()` / `cachedRef()` 读。
- **无改 gate**：`onShowGridMenu` / `snapshotOf` / `resolveRefForBurst` / `frozen` 分支不在 diff 内；`src=cached>frozen>view` 上位裁决未动。
- **无改 `exclude`**：`:1867-1875` `exclude=emptySet<String>()` + KDoc 不在 diff 内，R81 用户拍板未倒退。
- **无改 LogX 缓冲**：`LogX.kt:22 MAX_LINES=5000` / `:83-85` 环形覆盖未动（方案 Q2.2 已否决该路线）。
- **首挂日志保留**：`:755` `LogX.i("FF g0-ref mounted classes=... hooked=$ok")` 逐字保留；且测试 `nativeStatusKeepsMountedEvidenceLog`（`:266-270`）专门锁它不被删。
- **无改开关/配置**：diff 无 `enabled` 赋值、无新增 Kv、无广播。

[DONE V3]

## V4 通道（op=forward sub=stat 已调用 nativeStatus，无需改 EntryReceiver / 无新增广播）

**判：PASS。** 端到端链路实证，全程既有通道、零新增接线：

1. `EntryReceiver.kt:726-743`：`op=forward` 分支 → `:727` `sub = getStringExtra("sub") ?: "stat"` → `:738-742` `LogX.i("FORWARD " + ForceForward.probe(sub, talker, v))`。**`EntryReceiver.kt` 不在本轮 diff 内**，无需改。
2. `ForceForward.kt:2813-2818`：`probe(sub)` 的 `"stat"` 分支 → 既有统计串 + `nativeStatus()`（`:2818`）。该调用**本轮未改**（diff 无此 hunk），测试 `statStillReachesNativeStatus`（`:282-286`）锁住它。
3. `nativeStatus()` 是 `internal fun`（`:2874`），被同对象 `probe` 调用即可；无需新增广播、新增 probe 子命令、新增文件或新 `op`。
4. 读回方式：`dev.py` 发 `op=forward sub=stat` → 日志行 `FORWARD enabled=... lastPlan=... nativeInjectedOk=... g0Mounted=... g0Hooked=...` 一次抓全（方案 Q5.5-1 / 台账 `:4984` 已用同口）。

[DONE V4]

## V5 并发与副作用（nativeStatus 从 probe 线程调用：cachedRef 与 cachedG0At 的锁/重入/脏读；runCatching 覆盖；NA 不误导）

**判：PASS。** 逐风险点核：

1. **无死锁/重入**：`nativeStatus()` 先 `runCatching { cachedRef() }`（`:2875`），`cachedRef()` 内部 `synchronized(pressLock){...}`（`:1718-1721`）取完即释放并返回；之后 `:2876` 另起 `synchronized(pressLock){ cachedG0At }`。两次加锁是**顺序、非嵌套**，不存在「持锁再调 `cachedRef()`」的重入场景。`pressLock = Any()`（`:345`）是同一把锁，与 g0 回调（`:731`）、门禁（`:1747`）、快照（`:1820`）同锁，读到的 `cachedG0At` 与 `cachedRef()` 内部取的是同一份受保护状态，无脏读。
2. **反射只读、异常不崩 stat**：`:2875` 外层 `runCatching{...}.getOrNull()` 包住整个 `cachedRef()`；其内部 `msgRefFromH9`（`:1691-1696`）6 个字段逐个 `runCatching`，`msgRefOf`（`:1680`）也是 `runCatching`。任何反射失败都降级为 `ref=null → NA/0`，不会把 stat 打崩；`probe` 外层还有 `:2864` `.getOrElse` 兜底。✅
3. **原子读无锁需求**：`g0RefHooksMounted`/`g0HookedCount` 均为 `Atomic*`，`.get()` 线程安全；`nativeInjectedOk` 是 `@Volatile`（`:393`）。
4. **`NA` 不误导**：`:2877-2879` 注释与逻辑明确「无有效缓存报 NA，0 会被误读成刚刚命中」；`cachedRef()` 自带时效校验 `:1723`（`cachedAt<=0 || cachedAt<burstStartAt → null`），故陈旧缓存不会回报小 age。真机判据读「小 age + 匹配 msgId」，不会把 NA/0 当命中。✅
5. **副作用为零**：`cachedRef()` / `msgRefFromH9` 全程反射读字段，不写缓存、不发消息、不改开关；`nativeStatus()` 不被 `on/off` 等子命令调用，只在 `stat` 读路径。

- **残留观察（非必修）**：`ref`（`:2875`）与 `cachedAt`（`:2876`）分两次加锁读取，极端情况下两次之间若爆发新 burst（`cachedG0At` 被重写，`cachedG0Ref` 被清空），可能读到「新时间戳 + 旧 ref 已失效」或反之的瞬态组合。后果仅是 age 在单次 stat 里短暂失真；`g0RefMsgId` 与用户可见事实（V8）可交叉证伪，且 stat 是辅助判据、非主判据。不改代码即可接受。

[DONE V5]

## V6 单测与变异有效性（6 功能用例锁规格；3 变异有语义；bodyOf CRLF 可靠；无假阳性）

**判：PASS。** 新增 122 行（13→22 例=9 新增：6 功能 + 3 变异），逐项核：

**6 功能用例确实锁规格**（`R73LatestMsgFixTest.kt:251-300`）：
- `nativeStatusExposesG0Fields`：9 条断言同时锁 7 个 stat 字面量 + `cachedRef()` 同源 + `synchronized(pressLock)` 读锁（`:254-262`），比任务要求的「7 字段」更严。
- `nativeStatusKeepsMountedEvidenceLog`：锁首挂旁证日志不被删（`:268-269`）。
- `g0HookedCountTracksOk`：锁 `set(ok)` 存在**且**在 `ok += hookAll` 之后（`:275-278`），即同源同值的顺序锁。
- `statStillReachesNativeStatus`：锁 `probe` 的 `stat` 分支仍调 `nativeStatus()`（`:284-285`）。
- `g0HookedZeroIsReported`：纯逻辑复刻 `statHooked(0,134)=0/134`、`reportedHooked(0)=0`、`reportedHooked(7)=7`（`:290-293`），锁「不隐藏失败」。
- `g0RefAbsentLeavesNaAndZero`：锁 ref 缺失留 `NA/0`、不给假新鲜度（`:298-299`）。

**3 变异有语义**（`mutateLine:348-355` 强制 marker 命中 `idx>=0` 且替换后 `next != lines[idx]`）：
- M1 删 `g0Hooked=` → 字段锁 `g0Hooked=` 在 body 中消失 ⇒ 变红（`:304-308`）。
- M2 `set(ok)`→`set(134)` → `reportedHooked(0, mutated)` 由 0 变 134 ⇒ 逻辑复刻红（`:311-317`）；同时生产源码断言 `g0HookedCount.set(ok)` 与顺序锁也红 ⇒ 主会话实测 3 例红与此一致。
- M3 删首挂日志 → `nativeStatusKeepsMountedEvidenceLog` 红（`:320-324`）。

**工具可靠性**：
- `bodyOf`（`:329-345`）用 `src.lineSequence()` 按行切分（Kotlin 的 `lineSequence` 对 CRLF/LF 均正确去终止符），再按 `{`/`}` 深度取函数体，**CRLF 下可靠**，规避整段 `replace` 的等价变异假象。
- `mutateLine` 按行索引变异 + 双重断言（命中且不同）确保「变异确有语义」，非等价变异。

**假阳性评估（残留观察，非必修）**：`reportedHooked`（`:244-245`）用源码字符串 `"g0HookedCount.set(ok)" in src` 判定计数来源——
- 对**目标变异 M2** 判定正确（写死 134 后字符串消失 ⇒ 上报 134，变红）。
- 脆弱点 A（假报警）：若有人做等价重构（如加空格/临时变量），字符串不再匹配 ⇒ 即使生产正确也报 134 使用例红。属「过度敏感」，不会漏掉真 bug。
- 脆弱点 B（漏报）：`reportedHooked` 扫**整份源码**而非仅函数体，若在别处注释里出现该字面量，理论上可掩盖 M2 变异。**当前源码核对**：KDoc `:383`、行尾注释 `:744` 均**不含** `g0HookedCount.set(ok)` 字面量 ⇒ 当前无此漏报风险。
- 主会话已用**真源码变异**（非纯复刻）set(ok)→set(134) 得 3 例红、还原重跑绿（台账已记），是比字符串代理更强的有效性证据。

[DONE V6]

## V7 分包/档位/红线（1 功能文件 + 0 lane 合法；档位 Flash；主会话无 Pro 类活；三档红线）

**判：PASS。** 按 `CLAUDE.md` §四①/②/⑥ 与台账（`:6834-6853`）逐核：

- **分包下限（§四①）**：`git diff --stat` 实证 3 文件 = 1 功能文件 `ForceForward.kt` + 1 单测文件（不计功能文件）+ 1 台账（非功能文件）。⇒ 改动面 = **1 个独立功能文件** ⇒ 第三行 **0 个实现 lane 合法**，且台账 `:6837-6838` 已写明理由「单一功能文件且判据已由 Pro 方案定稿；D7-b/D7-a/恢复 exclude 本轮一律不做」。✅
- **§四①②冲突取严**：本改动虽落在 Hook 文件，但**产出物性质**是「按已定稿判据接线 + 计数赋值 + 单测」，非「判据设计/根因推理/Hook 链路推导」（均在 Pro 方案阶段完成并定稿，见 `docs/_r73_d6d7_plan.md` Q2/Q5）。故 §四②判 **Flash**，不触发「单一 Hook 文件须派 Pro lane」的取严条款。✅
- **主会话是否做 Pro 类活（§四④⑦）**：diff 无判据设计/根因推理/Hook 链路推导——新增的只是 1 个 `AtomicInteger` 字段、1 行 `set(ok)`、`nativeStatus()` 字段暴露，全部按 Q2.2 规格逐字接线；开工前台位结论已写入台账 `:6835-6836`。无违规。✅
- **档位正确性**：Flash = `custom-local:deepseek-flash`，与被审产出物（接线+单测）匹配；复核档位 = 被审改动档位 = Flash（§四②，与「复核是否读源码」无关）。
- **三档红线（§四②/方案 Q5.4）**：
  - 进入：主会话只改 2 个代码文件 + 台账；子代理（本复核）全程只读，只收 `git diff` 正文、未跑 gradle/adb、未装机、未碰开关；✅
  - 返回：只交付代码/单测/复核文档，未自称真机验证；✅
  - 复位：变异后逐字还原并复跑绿，D7 文件一字未动，未改设备状态；✅
- **⑥ 真机前交叉复核**：本动作即闸门本身，diff 正文已交第二视角（本代理），并顺带核了 ①分包 与 ⑦Pro 类活。✅

- **流程提示（给 team-lead，非代码必修）**：§四②规定「复核档位 = 被审改动档位」，本复核对象为 Flash 类接线/单测 ⇒ 复核 lane 应为 Flash（`custom-local:deepseek-flash`）。本代理实际运行在 `hy4flash-free`（Lite/免费档）。此为派发侧档位选择问题，不影响本轮代码能否上真机的裁决；请 team-lead 知悉，后续同类复核按 Flash 派发。

[DONE V7]

## V8 反向判据（改错时真机可回读反证，非内部计数自嗨）

**判：PASS。** 给出三条可回读反证，并说明为何不是内部计数器自嗨：

1. **硬编码满钩的反证（最直接）**：若有人把 `set(ok)` 写死成 `134`（变异 M2），而真机因 dex 未就绪导致 g0 钩子全失败（`ok==0`，`:750-754` 复位标志），则 `op=forward sub=stat` 会同时回报 `g0Mounted=false`（`:751` 复位的 AtomicBoolean，独立于计数）与 `g0Hooked=134/134`（写死的假值）——**两个独立源互相矛盾**；更关键的是用户可见事实必失败：长按最新一条 → 菜单不出「转发（模块）」或点击后无 `FF NATIVE added` / 消息未到达（台账 `:4984` 4/4 判据）。主判据「消息真到达」根本不读 `g0HookedCount`，故能证伪自嗨。
2. **ref 张冠李戴的反证**：若 `g0RefKind`/`g0RefMsgId` 被写死或取自别的源，则 `op=forward sub=stat` 的 `g0RefMsgId` 不会等于长按那条的 msgId；而 `op=forward sub=snap`（走**生产快照链** `snapshotOf` → `msgRefOf`，`ForceForward.kt:2810-2811`）与实时 `FF ref src=cached msgId=… kind=…`（`:1753`）来自**不同代码路径**，三者必须逐字对齐。任一不符即为可回读反证。
3. **零钩却注入的反证（任务点名场景）**：`g0Hooked=0/134` 但 `nativeInjectedOk=true` 意味——原生菜单注入成功（`:393` 由注入观察独立置位），但 g0 降级 ref 源全失败 ⇒ 最新一条的门禁 `hasRef` 可能为空（`:374` 链），真机表现应是「菜单可能不出/点下去 SKIP」；这正对应已闭环的 `ok==0` 回滚重试场景（Q2.3-「`g0Hooked=0/134` 才是 FAIL，先按回滚重试、不直接退方案」），而非计数自嗨——因为 `nativeInjectedOk` 与 `g0Hooked` 来自**两条独立事实链**。

**为何不是内部计数器自嗨（统一论证）**：`g0Hooked` 的分子来自 `hookAll` 真实返回值累加（`:743`）、分母来自真实类清单（`:269`）；`g0Mounted` 来自控制真实重试行为的幂等标志（`:716/:751`）；`kind/msgId` 来自门禁/快照**同一个** `cachedRef()`（`:2875`，`:1715`）。最终裁决者是**用户可见事实**（长按→菜单→选人器→消息真到达）与**独立探针**（`sub=snap`、`FF ref` 日志），二者都不读取 `g0HookedCount`/`nativeStatus()` 的计数器。计数器若造假，必然与这些外部事实冲突而被当场证伪。

[DONE V8]

## 总判

# GO

R73 D6 改动可上真机。V1~V8 全部 PASS，无必修项。

**结论摘要**：
- 5 个 g0 字段全部取自方案 Q2.1 指定的同源真值，无伪造/写死（V1）。
- `set(ok)` 与首挂日志同源同值，`ok==0` 回滚完整、部分成功不误判（V2）。
- 零行为变化：无新 hook / 无清缓存 / 无改 gate / 无改 `exclude` / 无改 D7 文件 / 无改 LogX，首挂日志保留（V3）。
- 通道为既有 `op=forward sub=stat` → `probe("stat")` → `nativeStatus()`，无需改 EntryReceiver、无新增广播（V4）。
- 无死锁/重入/脏读；反射全程 `runCatching` 兜底；NA/0 不误导（V5）。
- 6 功能用例锁规格 + 3 变异有语义，主会话真源码变异 3 红/还原绿有效（V6）。
- 改动面 1 功能文件 ⇒ 0 lane 合法且已登记；档位 Flash 正确；主会话无 Pro 类活；三档红线遵守（V7）。
- 有可回读的外部反证能证伪计数自嗨（V8）。

**非必修残留（已在对应 V 项注明，不改变 GO）**：
- V2：极窄路径下 `g0Mounted=false` 可能与残留正数 `g0Hooked` 短暂不一致——真机 stat 回读时两者交叉看即可。
- V5：`ref` 与 `cachedAt` 分两次加锁，极端 burst 边界 age 可能瞬时失真——用 `g0RefMsgId` 与用户可见事实交叉证伪。
- V6：`reportedHooked` 用源码字符串代理判来源，对等价重构过度敏感（只会假报红、不漏真 bug）；当前源码无漏报风险。
- V7：复核 lane 按 §四② 应为 Flash，本代理实际运行 Lite 档——派发侧流程提示，请 team-lead 知悉。

**上机后按方案 Q5.5-1 验收（辅助判据，非代替用户可见事实）**：
- 主判据：长按最新一条 → 菜单出「转发（模块）」→ 点击 → 选人器列出目标 → 选中后消息真到达（4/4 added + 成功发送）。
- 可回读：`op=forward sub=stat` ⇒ `g0Mounted=true g0Hooked=<实际>/134 g0CachedAgeMs=<小> g0RefKind=<真> g0RefMsgId=<长按那条>`。
- 反倒退：从「文件传输助手」会话转发仍能选回自己并成功发送（本轮未碰 `exclude`，按 Q3.2-4 复核无回归）。

[DONE ALL]
