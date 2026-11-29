# R88 · R70 判据剩余项执行方案（自审已补 9 项，待落码）

> 状态：**自审完成（2026-11-29），9 项必修 + 5 条并入建议已修回本方案**。
> 截至本版仍未改 `app/src/main`、未改单测、未装机、未跑任何真机场景。
> 来源：`docs/当前状态.md` §二 B1（R70 判据剩余 4 项）与 `docs/_r70_microx_delete.md` §5 / §7。
> 裁决：`docs/_r88_r70_selfreview.md` + `docs/_r88_r70_residual_review.md`（双轨均 `[DONE ALL]`）。
> 档位：Pro（判据设计 + 宿主通知链推导 + 失效边界裁决）。Pro/Flash 双 402 已登记，取③主会话自审 + 独立复审替代，三件套已在 `docs/派发审计台账.md` 登记。
> ⛔ 用户已授权后续落码与真机，但**先补规格、再落码**；空串实验属唯一有副作用动作，未到那一步前不得执行。

---

## [DONE] S1 现状裁决

### 已闭环（不要重做）
- **A′ 正向**：UI 删组后不冷启，727ms 内分组行消失，`gcs stat own` 减 1（`_r70_microx_delete.md` §5 第 6 条、`当前状态.md` §一 R70 行）。
- **关开关反向**（§7，2026-11-19 20:17）：只关 `chat.gconv_delete_notify`，库行照删但**无 `s4.b event=5` / 无 `p3.e` / 无 `p3.f`**，界面旧行冻结、冷启才消失 ⇒ A/B 因果闭环。
- **b2 建组不受本开关影响**：反向实验中建组仍秒出（`nativeInsert ... OK`、`event=2`）。

### 剩余 4 项（`当前状态.md` §二 B1）
| # | 项 | 性质 | 静态能否定案 |
|---|---|---|---|
| Q1~Q4 | 微X删组动态对照：`s4.b(5)` / `p3.f` / 真删 SQL / 肉眼 1~2s | 微X业务 dex 加密，静态受阻 | 否，必须真机侧观察 |
| P | payload 变异：具体 username → 空串，看是否触发全清分支 / 置顶重排 | 需制造一次 `event=5` 空串事件 | 否，且副作用风险最高 |
| M | 误伤反向：删组后真实会话行数/消息不变（`gcs stat other` 恒定） | 真机只读统计 + 人工点开真实会话 | 部分（源码可证只发事件不写库，但需真机坐实） |
| D | b2 建组 + A′ 删组双轨 A/B：`event=2` 进 / `event=5` 出互不干扰 | 真机 HCR 日志 | 否 |

### 源码边界（[源码实证]）
- `HostConvDelete.kt:14-21`：`k74/y0.b()` 只投递事件总线，**不写库、不删消息**；宿主 `s4.k/n/l` 才是真删 API，方案绝不调用。
- `HostConvDelete.kt:38`：事件码 5 = delete；`:19-21` 宿主删单行用**具体 username**，全清才用空串，空串会走 `p3.N=true + i3.r(null,1)` 全清分支。
- `HostConvDelete.kt:69-79`：`notifyDeleted(username: String)` 直接把传入字符串透传给 `s4.b(5,s4,username)` ⇒ **传空串无需改生产逻辑**，但需要一个探针入口。
- `GroupConvProbe.kt:138-168`：`op=gcs sub=stat` 已输出 `stat conv total/own/other`、`stat contact total/own/other`、`stat pinned ...`，误伤反向可直接用，零新增代码。
- `docs/_r70_microx_delete.md:195`：HCR 探针 `op=hcr sub=on/off` 已挂 13/13 hook，Q1~Q4 与双轨 A/B 可直接复用。

---

## [DONE] S2 D2 路线对照表

| 路线 | 核心动作 | 代码量 | 额外写库 | 竞态 / 副作用 | 失效场景 | 验证成本 |
|---|---|---|---|---|---|---|
| **R2 完整四项（推荐）** | 新增一个**只发事件探针**跑 payload 变异，其余三项用现成 `hcr` / `gcs` 探针 | ~2 文件（新探针 + EntryReceiver 接线）+ 单测，<120 行 | 无（探针只发 `s4.b(5)` 事件，不写库） | 空串事件可能触发全清分支/置顶重排 ⇒ 必须最后跑、冷启复位、设急停 | 微X未装则 Q1~Q4 转 UNKNOWN；空串实验若真触发全清需立刻停 | 一次装机 + 一轮真机（约 4 个动作） |
| R1 最小三项 | 跳过 payload 变异，只跑 Q1~Q4 + 误伤 + 双轨 | 0 行源码 | 无 | 无新增风险 | 「具体 username 更优」只停留在源码推断，未坐实 | 零装机，一轮真机（3 个动作） |
| R3 静态归档（⛔ **已否决**） | 把剩余 4 项标为「静态受阻 + 已定案不做」，不动设备 | 0 行 | 无 | 无 | 微X链与 payload 分支永远停在 [推断]；且 `当前状态.md:184-189` 明列这 4 项为**未完成**，`§三 已定案不做` 并无此项 ⇒ 与当前状态冲突 | 0 |

---

## [DONE] S3 推荐路线 R2：执行步骤（待自审后执行）

### 前置（一次做完，之后不再动开关）—— 自审修订版
1. **五个开关全回读**（`kvget`，不只三个）：`chat.gconv_enabled=true`、`chat.gconv_native_insert=true`、
   `chat.gconv_delete_notify=true`、`chat.gconv_sql_hide=false`、`probe.hcr.sqlwatch=false`。
   - ⚠️ `chat.gconv_sql_hide` 是 R89 查询层隐藏的**独立开关**，默认关但与 `gconv_enabled` 无联动；
     R89 真机验证时开过（`conv_list.md:168-172`）。残留开启时，微X组会话被**我方查询层隐藏**
     （数据一行不删、只改 SQL），Q2/Q4 的「行消失」混入我方效果 ⇒ 微X归因彻底失效。
   - ⚠️ `probe.hcr.sqlwatch` 是 HCR **唯一持久化开关**（`EntryReceiver.kt:223-225`）。残留开启时
     看到的是改写后 SQL、不是原文，不能当 Q3 证据。
2. `op=hcr sub=on`（确认 `sqlwatch` 仍 off）→ `op=logclear` → 记录 `op=gcs sub=stat` 基线
   （`conv/contact total`、`other`、`pinned`，**含 `conv own` 但不作为复位目标**）。
   - ⚠️ `other = total - own` 是 DB 行数派生（`GroupConvProbe.kt:145-146`），且 R89 已证隐藏发生在查询层、
     DB 行仍在 ⇒ **`other` 恒定 ≠ 用户可见会话行数不变**。凡写 `other` 判据处必须并列「肉眼/点开坐实」。
3. 微X侧测量时**唯一自变量** = `chat.gconv_enabled=false`（**必须冷启**）；测完恢复 true 并冷启。
   - 冷启依据（别照抄 `_r70_microx_delete.md` §5 的「改完不冷启」）：`Keys.kt:92` 明说切 gconv 需冷启，
     `HostConvDelete.kt:55` 在 install 时读一次 gate。这是本轮**唯一必须冷启**的自变量。
   - ⚠️「微X侧唯一自变量」只在「我方是否介入微X链」层面成立，**不是系统级单变量**：
     `gconv_enabled` 同时决定 A′ 的 gate 与分组页形态/回退。
4. **测试组隔离**：新建独立 R70 测试组（空成员 / 独立名字），记录其 `wxgrp_<hex>`。
   ⛔ 不得拿 R89 验收用的分组「123」（5 名成员）做删组 —— 会破坏 R89 可复验基线，
   且那 5 个会话在主列表隐藏状态下肉眼无法判断分组行是否消失。

### 动作 A：误伤反向 M（零新增代码，先做）
- UI 删第 4 步新建的 R70 测试组（不冷启）。
- **升档判据（用户可见事实）**：真实会话列表行数不变 + 人工点开 2~3 个真实会话，消息条数与内容完好。
- **辅助（不得单独裁决）**：`gcs stat` 的 `conv other` / `contact other` **恒定**；
  `conv own` 减 1 属**已闭环正向判据的引用**（`_r70_microx_delete.md:265` count 1577→1576），不是本轮新判据。
- ⚠️ 诚实边界前置：`other` 是 DB 派生计数、不是用户可见行数（R89 已证隐藏在查询层），
  且 S6 声明「不证明消息逐字节不变」——看 `other` 时必须并列肉眼/点开结论。

### 动作 B：双轨 A/B D（零新增代码）
- 建组：HCR 见 `s4.b event=2` → `p3.f cursor+1` → 肉眼 1~2s 秒出。
- 删组：HCR 见 `s4.b event=5` → `p3.e event=5` → `p3.f cursor-1` → 肉眼 1~2s 秒消。
- ⛔ **互斥判据（原写法是 AND，不是互斥，已纠）**：
  - **建组动作内不得出现 `event=5`**；
  - **删组动作内不得出现 `event=2`**；
  - 即「另一事件必须**缺席**」，不是「两者都要看到」。
- `p3.f cursor+1/-1` 会被消息到达改变 ⇒ **只作辅助**；升档靠肉眼秒出/秒消。
- 与 §7 关系：`_r70_microx_delete.md:267` 只坐实「关 delete_notify 时建组仍秒出」，
  未坐实**正向互斥** ⇒ 本动作是补缺口，不是重做。

### 动作 C：微X动态对照 Q1~Q4（需微X在线）
- 关 `chat.gconv_enabled` + 冷启（前置第 3 条）→ 前置第 1 条复查 `gconv_sql_hide=false` / `sqlwatch=false`
  → 微X建测试组 → 微X删组，HCR 全程开。
- Q1：删组瞬间有 `s4.b event=5 user=wx__c_<hex>` ⇒ 坐实微X走宿主通知链。
- Q2：`p3.f` 命中、`cursor`/`getCount` -1、`item` 少一行。
- Q3：HCR `sql delete` 是否出现 `wx__c_` 行 ⇒ 区分宿主 API 删 vs SQL 直写。
  ⚠️ 原句「两种都不影响我方方案」是**推断写成定案**，已删；只能在真机结果出来后写，
  且须限定为「**用户可见效果**一致，实现不同」——微X若走 `s4.k` 删行，我方「只发事件 + 自己 execSQL 删行」与它并不相同。
- Q4：肉眼 1~2s 内消失（唯一用户可见事实）。
- ⛔ **升档条件（原「四者全中」错配，已纠）**：必要条件只有 **Q1（宿主通知链）+ Q4（肉眼即时）**；
  Q2/Q3 降为**机制细分证据**（`cursor`/`getCount` 会随消息到达波动，不能据其波动否决已肉眼可见的现象）。
  两者齐备才把 `_r70_microx_delete.md` §1.2 的 [推断·高] 升为 [真机实证]；缺任一保持 [推断]。

### 动作 D：payload 变异 P（最后做，急停优先）—— 自审重写
- 需新增探针入口（见 S4）：`op=gconvdel sub=empty` → 调 `HostConvDelete.notifyDeleted("")`。
- ⛔ **探针不是安全探针**：`notifyDeleted`（`HostConvDelete.kt:69-79`）无 `isEnabled()` 检查，
  它**绕过**生产 gate（gate 只在调用方 `GroupConvStore.kt:175/:236`）；**关开关拦不住空串事件**。
  `hostCl == null` 时只打 warn 返回（`:70-73`）⇒ 无副作用可能是「探针根本没发出去」的假阴性。
  ⚠️ **前置姿势纠正（2026-11-29 落码后自查）**：源码里**没有** `GCONV_DELNOTIFY installed` 这行日志
  （`HostConvDelete` 只有 TAG 常量、失败时 warn），不能用它做前置。
  正解：先发 `op=gconvdel sub=stat`，读回显 `installed=true` + `armed=true` + `fired=false`；
  若 `installed=false` 则冷启一次再 stat，仍 false 就停手（探针发不出去）。
  另过滤日志确认无 `no host classLoader` / `GCONV_DELNOTIFY ... fail`。
- **进入边界**：探针**只发一次**、禁连发/循环；调用前后各打一条带时间戳的审计日志。
- ⛔ **单变量对照（原两步基线不成立，已补第三对照）**：
  1. 正常删组（具体 username）—— 伴随 execSQL 删行；
  2. **对已不存在的 username 发同样 `event=5`** —— 不删行；
  3. 空串事件 —— 不删行。
  ⇒ 第 2、3 步之间唯一自变量才是 payload。否则「不触发全清」不能归因于 payload 差异。
- **观察与急停**：HCR 全量日志 + `gcs stat` 全量输出，前后各留一份逐行 diff（不能只盯预期指纹）。
  急停触发条件**同等两条**：① `p3.N=true` + `i3.r(null,1)` 日志指纹；② 肉眼真实会话行集体跳动/消失。
  命中任一 ⇒ **立即停止后续发送 → 记录 HCR 原文 → 冷启复位 → 报告用户**，不得继续做其它动作。
- **判据（原「或至少置顶重排」弱证据坐实强结论，已拆）**：
  - 「空串触发全清分支」与「空串触发置顶重排」**分别记录、分别定案**，不得用「或」并列；
  - 空串**未复现**任何副作用 ⇒ 全清分支保持 [推断·高]，**不得升档、也不得反推「空串安全」**；
  - 只有第 2/3 步的严格单变量对照出现差异，才坐实「具体 username 更优」。
- ⚠️ 这是本轮唯一有副作用风险的动作，必须放最后；不与其他动作并行。

### 复位（每个动作后）—— 空串实验用四件套
- **通用**：`op=hcr sub=off` **且** `op=hcr sub=sqlwatchoff`（`sqlwatch` 是唯一持久化开关，
  复位数它不算关）；微X测量后恢复 `chat.gconv_enabled=true` + 冷启。
- **空串实验专属四件套**（原「冷启 + `other/pinned` 回基线」不够，已纠）：
  1. `gcs stat` 的 `conv/contact total`、`other`、`pinned` 回到**动作 D 开始前的全局基线**；
     ⚠️ **不要求 `conv own` 回基线**（正常删组已预期减 1，恢复它要写库、违反只读红线）；
  2. **人工点开 2~3 个真实会话，确认消息条数与内容完好** —— `GroupConvProbe.stat` 只查
     `rconversation`/`rcontact`（`GroupConvProbe.kt:141-168`），**不查 `message` 表**，
     这是唯一能证明「消息没丢」的用户可见事实；
  3. 五个开关全部 `kvget` 回读：`gconv` / `native_insert` / `delete_notify` / `gconv_sql_hide` / `probe.hcr.sqlwatch`；
  4. HCR off + `sqlwatchoff`。
- ⛔ 若全清真发生：**冷启无法恢复消息** ⇒ 立即停手并报告用户；禁止用任何探针写库「修复」（全程只读红线）。

---

## [DONE] S4 自审后落码规格（Flash 档实现 + Pro 档复核）—— 六处漏项已补

⛔ **命名纠正**：原「只读发事件探针」措辞矛盾——模块自身不写库属实，但 `s4.b(5,s4,"")` 会**改宿主状态**。
统一改称「**只发事件 / 主动注入探针**」，文件头写明「非只读、有副作用、禁连发」。

- `wxgroup/app/src/main/java/com/lx/wxgroup/probe/GconvDeleteProbe.kt`：
  - `run(sub)` 只认 `"empty"` / `"stat"`；`empty` 调 `HostConvDelete.notifyDeleted("")`；其它 sub 返回 unknown。
  - **纯函数 seam（变异 1 可测的前提）**：抽 `payloadFor(sub): String?`，`empty → ""`、其它 → null；
    真调用链只读它的返回值。单测只断言这个纯函数，不去 mock `XposedHelpers.callMethod`。
  - **`stat` 必须有语义**（原无 DB 句柄、无状态，与 unknown 不可区分）：只回显
    `installed` / `hostCl != null` / `armed` 三项探针状态，不查库。
  - 每次 `empty` 调用打带时间戳的审计日志（事后区分空串事件来源）。
- `entry/EntryReceiver.kt` 加 `op=gconvdel` 分支：
  - ⛔ 线程模型纠正：原「与 `gcs` 同模型」**错**。`gcs`（`EntryReceiver.kt:208-219`）**不另起线程**，
    是 post 到 `GroupConvStore` 单一后台线程，注释 `:210` 明写不另起 `io{}`；
    `gconv`（`:195-204`）/ `xh`（`:183-192`）才是 `io{}`。
    ⇒ 本探针用 **`io{}`（与 `op=gconv` 同款）**，**禁止复用 `GroupConvStore` 业务线程**。
  - **纯函数 seam（变异 3 可测的前提）**：把 op 分派抽成可测纯函数（如 `opFor(intent): ProbeOp`），
    单测断言 `op=gconvdel` 映射到对应分支；否则 `GconvDeleteProbe.run` 的 unknown 用例测不到接线。
- `app/src/test/.../GconvDeleteProbeTest.kt`：
  - unknown sub 不触发事件；`empty` 只调用一次 `notifyDeleted("")`；
  - ⛔ **gate 语义纠正**：原写「不绕过生产 gate」**与源码相反**。`notifyDeleted` 无 `isEnabled()` 检查，
    探针**确实绕过** gate。单测须显式断言「关开关时仍发事件」，并注明这是刻意绕过、非 bug。
- **变异验证（先确认有语义；三条旧写法全不可执行，已重定）**：
  1. `payloadFor("empty")` 返回具体 username ⇒ 空串用例必须红（纯函数 seam 落地后才有 JVM 语义）；
  2. `opFor()` 漏 `gconvdel` 映射 ⇒ 分派用例必须红；
  3. 事件码 5 改 3（`EVENT_DELETE` 是 `private const val`，`:38`）⇒ **不是 JVM 用例**，
     改列为**真机判据**：改后 HCR 应看不到 `event=5`（需额外装机，与「改动攒齐再上机」冲突 ⇒ 不进三闸）。
  - ⛔ 不许把真机判据写成「三闸变异」，否则产出「0 条红」的假验证。
- **分工与闸**：子代理**只写码/单测，不跑 gradle**；三闸（`dev.sh test` / `assembleDebug` / 残留检查）
  由主会话统一跑。装机前交叉复核 diff（Hook/反射级改动 ⇒ 按 Pro 档复核，若 402 则三件套登记后主会话亲核）。
  改动面计数：新建探针 1 个功能文件单独计数，`EntryReceiver.kt` 属共享文件接线不计数 ⇒ **0 实现 lane 合法但须台账备注理由**。

---

## [DONE] S5 三档红线

- **进入边界**：本轮只读；不改 `GroupConvPlan.delete*Sql`、不动 `SYNC_THROTTLE_MS`、
  不调宿主 delete API `s4.k/n/l`、不改 `NativeConvInsert` b2 行为。
  ⛔ 补：**方案自审通过 ≠ 授权落码/装机**（虽用户已口头批准后续动作，仍须按 S4 规格派 lane 并复核）；
  空串探针只发一次、禁连发；进入前确认 `HostConvDelete.install` 已调、`hostCl` 非空。
- **返回边界**：只交付本方案文档；Q1~Q4 未真机前不许写成已证；子代理只写码/单测、不跑 gradle、
  不自行装机；落码与真机按用户已授权的范围分步执行，空串实验保持最后。
- **复位边界**：五个开关恢复基线（`gconv=true` / `native_insert=true` / `delete_notify=true` /
  `gconv_sql_hide=false` / `probe.hcr.sqlwatch=false`），HCR off **且 sqlwatchoff**，logclear 后不残留；
  空串实验后按动作 D「复位四件套」执行（含人工点开验消息），不要求 `conv own` 回基线。

## [DONE] S6 诚实边界

- 微X业务 dex 加密未解（R72 定案），Q1~Q4 只能真机侧观察，不能静态补证；若微X未在线，保持 UNKNOWN。
- `gcs stat other = total - own` 是**进程内 DB 行数派生**，既不能证明消息内容逐字节不变，
  也不是用户可见行数（R89 已证隐藏在查询层、DB 行仍在）⇒ 消息完好必须人工点开确认。
  该边界已**前置**到动作 A 判据与动作 D 复位，不只写在 S6。
- 全清分支是 dex 推断 [推断·高]：`p3.e` event=5 + 空串 → `p3.N=true` + `i3.r(null,1)` →
  `i3.s(null,1,null,true)` 清**内存 events 表** + 全量 requery（`_r70_microx_delete.md` §1.4），
  源码层面**未见 SQL 删行**；但真机未证，复位仍按「可能清消息」的最坏情况验（人工点开）。
  真机若未复现也不能反推「空串安全」——判据按实际 HCR 日志写，不按愿望写。

## [DONE] S7 自审修订记录（2026-11-29）
- 主会话自审 `docs/_r88_r70_selfreview.md` + 独立复审 `docs/_r88_r70_residual_review.md` 双轨 `[DONE ALL]`。
- **9 项必修全部落位**：前置 2（R89/sqlwatch 回读、空串复位四件套）+ 判据 3（互斥写法、D 第三对照、Q1/Q4 升档）+ 规格 4（线程模型、gate 绕过、变异 seam、stat 语义）。
- **5 条并入建议落位**：R3 明确否决、冷启依据、测试组隔离、急停日志指纹、`other` 边界前置。
- 状态：方案已具备落码条件；**本版成文时未改源码/单测、未装机**。
  后续落码四文件、三闸与真实变异结果见 `docs/派发审计台账.md` 2026-11-29 21:0x 段；装机仍待复核 go/no-go。

[DONE ALL]
