# R73 D6/D7 方案 · 主会话自审（2026-11-29）

> 对象：`docs/_r73_d6d7_plan.md`（Pro lane `r73-d6d7-plan`，221 行 `[DONE Q5]` + `[DONE ALL]`）。
> 自审方式：关键断言逐条回源码核对，不盲从子代理。本轮未改源码/单测/开关，未装机。

## 总判：**采纳**，按「D6 先做、D7-b 可选合并、D7-a 与 currentChatTalker 不做」执行；是否落码待用户拍板。

## 亲核属实（3 项关键断言）
1. **g0HookedCount 与日志同源**：`ForceForward.kt:733 var ok=0` → `:737 ok += hookAll(...)` → `:748 LogX.i("... hooked=$ok")`；
   方案要求在 `:737` 后 `g0HookedCount.set(ok)` 与日志同源同值 ✅。`:742-746 ok==0` 复位幂等并打 WARN 已闭环，方案未动 ✅。
2. **stat 回读口已存在**：`probe("stat")`（`:2807-2811`）已拼 `nativeStatus()`；`op=forward sub=stat` 是既有回读口 ✅。
   ⇒ 方案零新增 EntryReceiver 接线、零新增 hook、零新增文件，成立。
3. **D7-b 写回点确为无条件**：`ContactSqlSource.kt:353-362` `refreshed += Friend(nickname=textAt(ciNick), remark=…, alias=…)`，
   而 `textAt()`（`:345-347`）把「列下标<0」与「getString 反射失败」都折叠成 `""` ⇒ 瞬时失败会用空覆盖非空 ✅。
   方案改「新三列全空 && 旧 displayName 非空 ⇒ 跳过」比无条件跳过全空行更可解释，采纳。

## 采纳的重要裁决（避免倒退）
- **Q1 收敛**：7 条缺口中 6 条已闭环/用户拍板，真正开放仅 4 条（D6-a/b、D7-a/b）。
  子代理纠正了历史文档的行号漂移（`nativeStatus` 旧记 :1408 实为 :2860、`currentChatTalker` 旧记 :828 实为 :1848），已采纳。
- **Q3**：`exclude=emptySet()` 是 2026-11-28 用户拍板（允许转回文件传输助手），恢复排除 = NO-GO；
  `currentChatTalker` 取真值仅诊断用途且优先级最低，本轮不改。✅
- **Q4**：msgId 强比对若照搬 A 方案会以冻结 msgId 覆盖 g0 权威源，**推翻 g0 上位裁决** ⇒ 默认 NO-GO；
  仅真机实证发错时，在 `view` 兜底分支（`:1761-1766`）加 mismatch→SKIP，cached/frozen 分支不动。✅
- **Q2**：否决 Kv 持久化（主线程 mount 回调写盘扩大 ANR 面）、否决去幂等重打日志、否决调大 `LogX.MAX_LINES`（全局副作用）；
  选内存计数 + 既有 stat 回读，判据从「强对比」升级为「随时可回读事实」。✅
- **Q2 判据纪律**：`FF g0-ref mounted` 缺失**不算 FAIL**（会被环形缓冲冲掉 + 幂等后不再打），
  `g0Hooked=0/134` 才是 FAIL 且先按已闭环的 ok==0 回滚重试。没有把内部日志当硬判据 ✅。

## 自审补强（执行时必须写进规格）
1. **D6 计数 ThreadLocal/并发**：`g0HookedCount` 是 `AtomicInteger`，mount 回调在哪个线程须在落码时确认；
   stat 可能被另一线程读 ⇒ 用 Atomic 正确，但 `cachedRef()` 读 WeakReference 时要防解引用为 null 后字段取不到，
   取不到留 `NA/0`，**禁止伪造 134**。
2. **D7-b 旧值来源**：`typeByWxid`（`:311-312`）现为 `wxid→type`，要判「旧 displayName 非空」须扩成 `wxid→Friend`；
   落码须确认 `local` 列表（`allFriends()`）里昵称字段与 `Friend.displayName` 兜底链一致，别用错字段。
3. **反倒退对照是必跑项**：从「文件传输助手」会话转发必须仍能选回自己并成功发送（台账 :6570-6572），
   这条在 D7-b 落码后也要跑一遍 —— 昵称守卫若误伤 filehelper 会表现为「选人器里它没名字/消失」。

## 分包与档位（方案 Q5，自审认可）
- 只做 D6：1 功能文件 ⇒ 0 实现 lane 合法（台账备注「单一功能文件」）；D6+D7-b：2 功能文件 ⇒ ≥1 lane。
- D6 属 Flash（按现成判据接线 + 单测）；方案生成本身是 Pro 类产出，已按 Pro lane 派出，合规。
- 装包前交叉复核 diff + 顺带核 ①分包下限 ⑦Pro 类归属。

## 下一步（待用户拍板）
- A：只做 D6（推荐，零新增 hook/文件，收益/成本比最高）。
- B：D6 + D7-b 合并（2 文件，多一行守卫 + 单测）。
- C：暂不落码，先固化方案。
- ⛔ 无论选哪个，D7-a 与 `currentChatTalker` 接真值都不进本轮。
