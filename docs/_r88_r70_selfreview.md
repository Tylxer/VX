# R88 · R70 剩余项方案 —— 主会话自审（2026-11-29）

> 对象：`docs/_r88_r70_residual_plan.md`（[DONE ALL]，状态「方案待主会话自审」）。
> 本轮只读：未改 `app/src/main`、未改单测、未装机、未跑真机。
> 依据：`CLAUDE.md`、`docs/_r70_microx_delete.md` §1.4/§5/§7、`docs/当前状态.md` §二 B1、
> `HostConvDelete.kt`、`GroupConvProbe.kt:138-168`、`EntryReceiver.kt:200-218`、`Keys.kt:92`。

## 总判
**方案骨架可用（R2 推荐成立），但有 2 条执行前必补、3 条表述必纠；补齐后才可进入落码/真机。**
本轮不授权落码、不授权装机。

## [DONE S1] 必补（执行前写回方案）

### N1 · 前置缺 R89 开关复核 —— 会让「肉眼消失」判据失效
`ConvSqlHide`（R89）是**进程内 A/B**，冷启回落默认关，但方案 S3 前置只核了 3 个 gconv 开关，
没核 `op=convsqlhide sub=status`。若它处于 on：分组涉及的会话本就不在主列表，
动作 A/B/C 的「肉眼 1~2s 消失 / 秒出」和「分组行可见」全部被污染。
- 补：每次冷启后 `op=convsqlhide sub=status` 必须为 disabled，且 HCR 日志无 `HIDE hit`。
- 依据：R89 阶段2 真机双向对照（主列表消失 / 分组页 `123 (5)` 全可见）已证该开关直接改变可见性。

### N2 · 空串实验的副作用写重了，但复位判据写轻了
`_r70_microx_delete.md` §1.4 逐字：`p3.e` 在 event=5 且 payload=="" 时置 `p3.N=true` +
`i3.r(null,1)`；`i3.r` 只是 `i3.s(null,1,null,true)` 的包装，内部 **`i3.g HashMap.clear()` + `i3.u` +
`p3.f` 重查 + `notifyDataSetChanged`** —— 清的是**内存 events 表**，不是 SQL 删行。
- 纠：方案 S2「副作用风险最高」应改为「UI 缓存全量重置 / 置顶重排风险最高，**不删库行**」。
- 补：复位判据不能只看 `gcs stat other`（进程内计数）；必须加**肉眼顺序回基线** +
  `gcs stat pinned` 回到冷启基线 + 冷启后复核。否则「置顶重排未复位」会被计数漏判。

## [DONE S2] 表述必纠（落码规格会照抄，错了就返工）

### N3 · `op=gconvdel`「与 gcs 同模型」是错的
`EntryReceiver.kt:208-218` 的 `gcs` 是 **post 到 `GroupConvStore` 单一后台线程**，
不是 `io {}`；同文件 `:200` 的 `gconv` 才用 `io { Thread }`。
- 纠：落码规格改为「与 `gconv` (:200) 同款 `io {}`」，或显式新建专用单线程并写明。

### N4 · 变异 2 是伪 JVM 变异
S4 变异「事件码 5 改 3 ⇒ HCR 判据对应用例必须红」—— HCR 是**真机探针**，JVM 单测不会红。
若把它算进三闸内的变异验证，就是「等价变异 0 条红 = 假验证」的同族错误。
- 纠：只把变异 1（`notifyDeleted("")` 改具体 username）、变异 3（漏接 `op=gconvdel`）算 JVM 变异；
  事件码改动降格为真机 A/B 判据（改后 HCR 应看不到 `event=5`）。

### N5 · 「改完不冷启」冲突要写清依据
`_r70_microx_delete.md` §5 抬头写「一次只动一个变量、**改完不冷启**」；
S3 前置 3 写「关 `gconv_enabled` 后**冷启生效**」。后者是对的（`Keys.kt:92` 明说切 gconv 需冷启，
`HostConvDelete.kt:55` 在 install 时读一次），但方案没给出处，执行者照 §5 字面做会漏冷启
⇒ 微X 对照时我方 hook 仍开，自变量不唯一。
- 补注：本开关是**唯一必须冷启**的自变量，依据 `Keys.kt:92` / `HostConvDelete.kt:55`。

## [DONE S3] 建议补强（不阻挡，但建议写进方案）

- **测试组隔离**：S3 动作 A 只说「一个测试分组」。R89 验收用的分组「123」（5 名成员）仍在库里，
  拿它做删组会破坏 R89 的可复验基线；且那 5 个会话在主列表隐藏时容易误判。
  应指定新建独立 R70 测试组（空成员 / 独立名字），并记录其 `wxgrp_<hex>`。
- **Q3 措辞**：「两种都不影响我方方案」应限定为「**用户可见效果**一致，实现不同」。
  若微X走宿主 API `s4.k` 删行，我方「只发事件 + 自己 execSQL 删行」的模型与它并不相同。
- **进入边界**：S5 只写「本轮只读」，容易被下一次执行轮读成「可开真机」。
  应与返回边界同样写明：**自审通过 ≠ 授权落码/装机**，需用户另行确认。

## [DONE S4]  affirmed（核对属实，不要改）
- `HostConvDelete.kt:14-21`：`k74/y0.b()` 只投递事件总线，不写库不删消息；`s4.k/n/l` 是真删 API，方案不调 ✅
- `HostConvDelete.kt:38` / `:69-79`：事件码 5 = delete；`notifyDeleted(username)` 原样透传，传空串无需改生产逻辑 ✅
- `GroupConvProbe.kt:138-168`：`gcs stat` 已输出 `conv/contact other`、`pinned`，误伤反向零新增代码 ✅
- §7 关开关反向、`b2` 建组不受影响、A′ 正向 727ms：三项已闭环，方案未重复未推翻 ✅
- `gcs stat other` 是进程内计数、消息完好须人工点开：S6 诚实边界遵守 ✅

[DONE ALL]

## [DONE S5] 子代理复审合流（Q1/Q2，产物 `docs/_r88_r70_residual_review.md`）
独立复审抓到 4 条主会话漏掉的实质问题，**全部采纳**：
1. **B 双轨判据把互斥写成并列**（正中 MEMORY 判据纪律）：方案 `:58`"event=2 与 event=5 必须一进一出"是 AND，
   不是互斥。真互斥须写成「建组动作内不得出现 event=5」「删组动作内不得出现 event=2」，即**另一事件必须缺席**。
   `p3.f cursor+1/-1` 会被消息到达改变，只能作辅助。
2. **D 基线非单变量**：正常删组伴随 execSQL 删行，空串探针只发事件不删行 ⇒ 两者差一个变量，
   "不触发全清"不能归因于 payload。须补第三对照：对**已不存在**的 username 发同样 event=5（不删行）。
3. **`notifyDeleted` 没有 `isEnabled()` 检查**（`HostConvDelete.kt:69-79`）：探针是**绕过**生产 gate，
   关开关拦不住空串事件。S4 原话「开关关时仍可调（不绕过生产 gate）」与源码相反，必改。
   进入前还须确认 `hostCl != null`（日志无 `no host classLoader`），否则「空串无副作用」= 探针根本没发出去。
4. **复位判据证明不了消息没丢**：`GroupConvProbe.stat` 只查 `rconversation`/`rcontact`，不查 `message`。
   复位四件套：`gcs stat` 回基线（不含 own）+ 人工点开 2~3 个真实会话验消息 + 全开关回读
   （含 `gconv_sql_hide`、`probe.hcr.sqlwatch`）+ `hcr off` **及 `sqlwatchoff`**。
另采纳两条：Q1/Q4 才是微X升档必要条件（Q2/Q3 降为机制细分证据）；急停触发不得只等肉眼，
`p3.N=true` / `i3.r(null,1)` 日志指纹即同等急停条件。

## [DONE S6] 子代理复审合流（Q3）
- **「只读探针」命名错**：模块自身不写库，但 `s4.b(5,s4,"")` 会改宿主状态 ⇒ 必须改称「只发事件 / 主动注入探针」，文件头写明非只读、有副作用。
- **线程模型**（与我 N3 一致）：`gcs` 不另起线程（post 到 `GroupConvStore` 专用线程），`gconv`/`xh` 才 `io{}`；用 `io{}` 并禁止复用业务线程。
- **三条变异当前全不可执行**（比我的 N4 更严）：变异 1 需抽 `payloadFor(sub)` 纯函数 seam；变异 2 的事件码是 `private const val` + 真机日志判据，单测够不着；变异 3 的 unknown 用例测不到 `EntryReceiver` 的 op 分派。⇒ 先补可测 seam，或明确标为真机判据，不能混写「三闸变异」。
- **`stat` 子命令无语义**：新探针无 DB 句柄也无状态 ⇒ 只回显 install/hostCl/armed，或删掉该 sub。
- **分工**：子代理不跑 gradle，编译与全量单测由主会话统一跑；Hook/反射级复核仍按 Pro 档派，主会话自审不能替代（与既往「双 402 → 主会话自审」的例外并列记录，执行前请用户拍板）。

## [DONE S7] 子代理复审合流（Q4）+ 最终裁决
- Q4 无正面推翻，但补 3 条：`gcs stat other = total - own` 连「用户可见行数」都不是（R89 已证隐藏在查询层、DB 行仍在），
  必须肉眼坐实；`gconv_enabled` 同时决定 A′ gate 与分组页形态，「微X侧唯一自变量」只在「我方是否介入微X链」层面成立；
  R3 静态归档与 `当前状态.md:184-189` 的「未完成」冲突，推荐 R2 的同时须**明确否决 R3**。
- 方案 `:5` 的自审替代须在台账登记「替代方案 + 档次不足 + 自审产出」三件套（已在本轮台账补齐）。

### 最终裁决（合流）
- **R2 路线不推翻**，但 `_r88_r70_residual_plan.md` 属 **NO-GO 现状**：2 条执行前必补（R89/sqlwatch 前置、空串复位四件套）、
  3 条表述必纠（互斥写法、gate 绕过、线程模型）、子代理另加 4 条（D 第三对照、探针命名、变异 seam、stat 语义）。
- 合计 **9 项必修**，全部只在方案文档层；本轮**不落码、不装机、不碰开关**。
- 下一步需用户明确：① 是否把 9 项修回方案文档；② 是否授权后续落码（含 Pro 档复核）与真机（含空串实验）。
