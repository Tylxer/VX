# R100 复验结论（第二轮）

**判定：NO-GO**（P0-1 主症已修，但清洗预算**无跨轮游标** ⇒ 超过 2000 个 txt 后永远洗不到后面的，
「历史 txt 全部去链接」仍不成立；另有 `SCAN_MAX_IDS` 把 sink 一起截断的同类问题）

复核范围：只看本轮改动（`legacyTxts` 收集 + 轮末清洗块 + `CLEAN_TXT_PER_RUN` + `cleanLegacyTxt` 改 tmp+rename
+ `stripLinksInExportedText` 两道护栏 + `renderText` 去媒体段 + 5 例单测）。R99 部分未重审。
全程静态阅读，未跑 gradle / adb，未改源码。行号以当前工作区为准。

---

## 逐条判定

| 项 | 结论 |
|---|---|
| 1. P0-1 清洗点可达、已移出主循环 | **已修**（见下，但覆盖不全 → 见 A） |
| 2. `legacyTxts` × `SCAN_MAX_IDS` | **修歪了**（`MomentsExport.kt:1009`）→ 见 B |
| 3. 预算语义 / 日志口径 | **修歪了**（`MomentsExport.kt:911-923`）→ 见 A |
| 4. P0-2 `.clean` + rename | **已修**（两处残留风险见 P2-1） |
| 5. P1 护栏（首行 + 行首） | **已修** |
| 6. 回归（签名 / 主循环复原） | **已修** |

---

## A（阻塞）预算没有跨轮游标 ⇒ 每轮都从第 0 个开始，第 2001 个之后永远洗不到

`MomentsExport.kt:911-923`

```kotlin
var budget = CLEAN_TXT_PER_RUN          // 每轮重置为 2000
var scanned = 0
for (f in legacyTxts) {                 // ← 每轮都从 index 0 开始
    if (budget <= 0) break
    budget--
    scanned++
    if (cleanLegacyTxt(f)) cleaned++
}
```

`legacyTxts` 每轮由 `scanExportedIds` 重新生成（`MomentsExport.kt:767`），顺序稳定；预算里**没有**
Kv 游标、没有 `runs` 取模轮转、也没有「洗完写版本位」——全文件 grep 只有 `:220` 那个常量。

⇒ 第 N 轮扫的永远是**同一批前 2000 个文件**（已洗过的 `readText` + 判 `://` 后返回 false，纯白读），
第 2001 个及之后**永远轮不到**。

为什么这不是「极端场景」：预算按**文件个数**消耗，不区分「干净/脏」。库里新格式（无链接）文件也占名额，
所以只要导出量涨到 2000+，哪怕盘上只有 10 个脏的旧文件，也可能全部躲在 2001 位之后 ⇒ 清洗**永久不收敛**。
`MomentsExport.kt:776` 的注释「可能全被预算挡在下一轮」写得像会推进，事实上不会推进。

**验收判据被破坏**：上一轮定的「第二轮 `cleaned=0` 且 mtime 不再变」在 N>2000 时照样满足，但盘上仍有链接
⇒ 这条判据现在**证明不了收敛**（叠加 P2-3 的不打日志，现场无法区分「洗完了」和「没轮到」）。

**改法（3 行，任选其一）**

```kotlin
// ① 轮转起点（推荐，不引入持久化状态）
val n = legacyTxts.size
val start = if (n > 0) (((runs - 1) * CLEAN_TXT_PER_RUN) % n) else 0   // runs 已在 :759 自增
var k = 0
while (k < n && k < CLEAN_TXT_PER_RUN) {
    val f = legacyTxts[(start + k) % n]; k++; scanned++
    if (cleanLegacyTxt(f)) cleaned++
}
// ② 或持久化游标：Kv int MOMENTS_TXT_CLEAN_CURSOR，洗到哪记到哪（同 backfill 的 FillCursor 风格）
```

另外顺手（1 行）：`if (cleaned > 0)` 改成 `if (scanned > 0)`，否则「扫了 2000 个、一个没改」什么都不打，
运维没法判断这轮到底跑没跑（这正是上一轮 P1-6 抱怨的同一个坑，只是换了个位置）。

---

## B（同轮改）`SCAN_MAX_IDS` 提前 return 会把 `txtSink` 一起截断

`MomentsExport.kt:1001-1011`

```kotlin
if (id != null) {
    out.add(id)
    txtSink?.add(k)
    if (out.size >= SCAN_MAX_IDS) return out   // ← 目录遍历直接中止，sink 只收到一部分
}
```

两个独立后果：
1. 去重侧：`out` 封顶 20000 后不再遍历——这条**本来就是既有行为**，靠 `:847` 的 `txt.exists()` 兜底
   （`:846` 注释也写明了），不算回归。
2. **清洗侧是新问题**：`legacyTxts` 也跟着只有前 ~20000 个（且 `out` 按 id 去重、sink 按文件计数，两者边界并不重合），
   遍历顺序之外的文件对清洗**完全不可见**，且没有任何日志提示「本次只扫了一部分」。

修法：让 sink 不被 cap 截断，`out` 保持原 cap（语义不变）

```kotlin
var full = false
...
if (id != null) {
    if (!full) { out.add(id); if (out.size >= SCAN_MAX_IDS) full = true }
    txtSink?.add(k)                       // 继续走完，靠 :997 的 guard<200_000 兜底不死循环
}
```

（若同时保留 B 的「继续遍历」，A 的轮转才有意义；两处建议一起改。）

---

## 逐条答复必查项

### 1. P0-1 是否真能收到货 — **是**（填空时机正确，路径无绕过）

- 填充点 `MomentsExport.kt:1005-1009`：对所有 `parseExportedId` 命中的**非目录**文件都 `sink.add`，
  与 `out.add` 同分支，覆盖全部被遍历到的目录（DFS 从 `rootDir` 起，`stack.addLast(k)` 对每个子目录入栈，
  `listFiles()` 失败只 `continue` 该目录，`:1000`）。
- 位置：`MomentsExport.kt:911`，在 `while` 结束（`:901`）之后、`return`（`:947`）之前，**已不在主循环里**。
- 路径核算：`runBlocking` 内共 5 个 return —— 4 个 `return bail(...)`（`:732/:740/:748/:756`，全在 `:759` 之前，
  此时尚未扫盘、没有 `legacyTxts`，跳过是正确的）+ 1 个正常 `return`（`:947`）。`759-946` 之间**没有任何 return**；
  循环内的 4 个 `break`（`:807/:809/:861/:900`）都落到 `:902-905` 之后，必然经过 `:911`。⇒ 无绕过。
- 语义也对：`stop`（空间 abort）时不动盘；`page == null`（sns 库未捕获）这种**降级轮**反而正好能洗盘，符合预期。

### 2. 预算语义 — **无 off-by-one，但口径见 A/P2-3**

`if (budget <= 0) break; budget--` ⇒ 恰好处理 2000 个（第 2001 次进来先 break），`scanned` 与之一致；
`scanned` 是「尝试过」、`cleaned` 是「真回写」，文案 `scanned=… changed=… total=…` 口径正确，没有把 skip 算成 change。

### 3. P0-2 — **已修，正确**

`MomentsExport.kt:960-981`：`.clean` 后缀 + `writeText` + `renameTo`，失败删 tmp，异常不污染 `w/er`。

- **`.clean` 不会被误认成 txt**：`parseExportedId`（`MomentsLogic.kt:458-460`）先 `endsWith(".txt")`，
  `123.txt.clean` 直接 null；`TEXT_EXT = ".txt"`（`:34`）。⇒ 不进去重集合，也不进 `legacyTxts`。
- **「rename 成功但目标还是旧内容」不存在**：rename 搬的是刚写好的 tmp，目标被原子替换。
- 残留风险见 P2-1（Windows fallback 的删旧分支）与 P2-2（`.clean` 垃圾文件）。

### 4. P1 护栏 — **已修，边界正确**

- `if (!raw.startsWith("snsId=")) return raw`（`MomentsLogic.kt:1311`）：手工文件一律不动。
- `indexOfLineStart`（`:1325-1329`）：`i == 0` 时 `while (i > 0 …)` 立即为假 ⇒ 返回 0，**正确**认作行首
  （且此分支在 `startsWith` 护栏下实际不可达 —— `media`/`mark` 不可能为 0，因为首行必须是 `snsId=`）。
- 连续出现两次：`indexOf` 取**首个行首**命中，第二处被一并截掉（媒体段语义正确）；正文侧则因首个命中是段头，不受影响。
- CRLF：行首判据看的是 `raw[i-1] != '\n'`，`\r` 在 `\n` 之前 ⇒ 仍判定为行首，不会漏。
- `while` 里未命中时 `indexOf` 返 -1 ⇒ 条件 `i > 0` 为假退出，返回 -1，调用方 `mark < 0` 走原样返回。正确。

### 5. 回归 — **已修**

- 唯一另一处调用点 `MomentsExport.kt:2033` 用默认参数 `scanExportedIds(File(cfg().root))`，
  `txtSink: MutableList<File>? = null` 默认不收集 ⇒ 行为与旧版逐字节一致（`probe subs=scan` 打印的 `ids.size` 不变）。
- 主循环 `txt.exists()` 分支 `:847-851` 已复原：只 `exported.add` + `sk++` + `continue`，不再调 `cleanLegacyTxt`。
- `renderText`（`MomentsLogic.kt:1331-1358`）确认不再写 `---- 媒体 ----`，且 `BODY_MARK` 走常量，与新护栏同源。

---

## 新引入 / 遗留问题

### P2-1 `cleanLegacyTxt` 的 Windows fallback 会先删后 rename，最坏丢文件（可恢复）
`MomentsExport.kt:974`：`tmp.renameTo(txt) || (txt.delete() && tmp.renameTo(txt))`。
若 `delete` 成功而 rename 失败，txt 消失、tmp 也被删（`:975`）⇒ 这条动态的 txt 丢失。
注释在 `:972-973` 说「下轮导出会重新写出来」——**只在 row 仍在 `SnsGuard.listCurrentSns` 时成立**
（撤回/删库的动态不会重写）。Android 上 rename 覆盖是原子操作，此分支基本走不到，故只列 P2；
真要做到零风险，可在删旧前先把旧内容 `renameTo("xxx.bak")`，成功后删 bak。

### P2-2 `.clean` 残留无回收
`:975` 删除失败（或进程在 `writeText` 后被杀）会留下 `xxx.txt.clean`，`parseExportedId` 忽略它，
于是永久垃圾、且不会被清。建议 `legacyTxts` 收集时顺手把 `*.txt.clean` 也收进来先删掉（或在 `cleanLegacyTxt` 入口
`if (name.endsWith(".clean")) return false` 之外加清理）。危害仅占空间。

### P2-3 日志只在 `cleaned > 0` 时打 ⇒ `cleaned=0` 仍然歧义
见 A 末段。改了它，A 的收敛判据才可观测。

### P2-4 单测仍有的两处等价/弱覆盖（不阻塞）
- `stripLinksDropsLegacyMediaSection`（`MomentsLogicTest.kt:1194-1204`）仍是 `contains/assertFalse` 断言，
  上一轮 P2-2 建议的「整串 assertEquals」未采纳 ⇒ 若实现顺手重排头（丢 `时间=` 行）仍全绿。建议改逐字节。
- 宿主白名单只覆盖了「`mp.weixin.qq.com` 不许吃」，没覆盖 `MEDIA_HOST_HINTS` 的第二支（`tc.qq.com`），
  「只留 `qpic.cn`」的变异仍存活（影响很小）。
- `.trimEnd()`（`MomentsLogic.kt:1314`）在现有样本里是**等价变异**：素材 `…今天天气真好\n` 只有一个换行，
  trim 掉再接 `\n` 与不 trim 结果相同。要钉住它，得用「媒体段前有空行/CRLF」的样本
  （`"…正文\n\r\n---- 媒体 ----\n…"`），预期输出只留一个 `\n`。
- `if (body.isEmpty() || …)`（`:1320`）仍是死条件（`looksLikeMediaUrl("")` 恒 false），用例守不住，属已知 P2-3。

---

## 结论

P0-1 的**调用点**修对了（可达、幂等、不污染导出计数），P0-2 与 P1 两道护栏也都对。
但「轮末清扫」现在缺一个**跨轮推进机制**：预算每轮从 0 开始 + `SCAN_MAX_IDS` 截断 sink，
两层叠加导致「一旦导出量 > 2000，后面的文件永远洗不到」，而这恰好是最需要清洗的老用户。
补 A（轮转起点或 Kv 游标，3 行）+ B（sink 不被 cap 截断，2 行）+ `scanned > 0` 日志（1 行）即可 GO，
无需再动 `MomentsLogic` 侧。
