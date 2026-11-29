# 朋友圈「已导出内容预览」修复复验（装机前只读）

- 复验角色：`moments-preview-verify`（只读子代理，复核档位 = Flash）
- 复验对象：上一轮 `docs/_moments_preview_review.md` 判 **NO-GO** 的 1 项 P1 + 6 条建议的修复结果
- 复验范围：`feature/MomentsExportPreviewPage.kt`（全文 268 行）、`feature/MomentsLogic.kt`（`renderText` :960-988 / `parseExportedId` :179-194 / `userDir` :136-145 / `UNKNOWN_USER` :36）、`test/.../MomentsExportPreviewTest.kt`（209 行 / 13 例）、`git diff -- ui/Rows.kt`
- 只读声明：本轮**未**跑 gradle、未执行任何 adb 命令、未装机、未改任何源码/配置/开关/台账；本文件是唯一写入产物。
- 方法：只做静态阅读 + 逐行推演 + 规格反推（不重复构建，不采信"绿"本身）。主会话的 13/13、1278 例、APK 3,387,776B 按声明记录，未复跑。

## 复验点骨架

- C1 P1 是否真修好（正文剥头贯穿 title/summary/详情）
- C2 剥头边界（无标记 / 有媒体段 / 空正文 / 正文含标记字符）
- C3 崩溃修复（短图片名 substring 越界、空序号、非数字序号）
- C4 建议项无回归（displayUser / readText 循环 / AbsListView.LayoutParams）
- C5 只读性
- C6 单测强度（13 例覆盖度、有无假绿）
- C7 档位 / 分包 / 红线
- 总判 GO / NO-GO

---

## C1 P1 是否真修好 —— **PASS（真修在数据入口，不是 UI 层打补丁）**

链路核对（`MomentsExportPreviewPage.kt`）：

| 环节 | 代码 | 结论 |
| --- | --- | --- |
| 入口剥头 | :100 `Moment(id, u.name, d.name, bodyOf(readText(f)), imgs)` | 唯一构造点已剥，`Moment.text` 从此**只含正文** |
| 主标题 | :108-111 `titleOf` 用 `m.text.lineSequence()...firstOrNull{非空}` | 基于已剥正文 |
| 副标题 | :114-119 `summaryOf` 用 `m.text.replace(Regex("\\s+")," ")` | 基于已剥正文 |
| 详情 | :224 `UiKit.label(ctx, m.text.ifBlank { "（这条动态没有文字）" }, 14f)` | 基于已剥正文，兜底重新可达 |
| 空正文兜底 | :110 `if (head.isEmpty()) ""`、:118 `if (brief.isEmpty()) imgs` | 正文为空时标题不出现悬空 `" · "` |

按 `MomentsLogic.renderText`（:960-988）真实输出推演：

```
raw = "snsId=-3447…\n作者=张三(wxid_a)\n时间=2026-11-28 21:00\n类型=1 来源=2 localFlag=50\n---- 正文 ----\n今天天气真好，出去走走\n---- 媒体 ----\nhttps://shmmsns.qpic.cn/…\n"
```

- `bodyOf`：`indexOf("---- 正文 ----")` 命中第 5 行 → 取其后 → `indexOf("---- 媒体 ----")` 截断 → `trim()` ⇒ `"今天天气真好，出去走走"`
- `titleOf` ⇒ `"张三 · 2026-11-28-2100 · 今天天气真好，出去走走"` —— **首行即"昵称 · 日期 · 正文首句"，与需求判据一致**
- `summaryOf` ⇒ `"无图 · 今天天气真好，出去走走"`（若带图则 `"N 张图 · …"`）
- 详情首行 = 正文；不再出现 `snsId=` / `作者=` / `类型=`

补充：剥头只做一次（scan 时），下游三处共用一个字段，不存在"列表剥了、详情忘了剥"的分叉；详情兜底 `ifBlank` 在真实导出下确实可达（正文只有占位串时仍非空，属正常显示）。

[P1 判定] 上一轮"每行显示 `snsId=…`、正文不可见"的真机形态被消除，且不是靠字符串替换掩盖。**PASS。**

[DONE C1]

## C2 剥头边界 —— **PASS（4 类边界逐条推演，无崩溃、无误剥主路径）**

实现（:121-137）：

```kotlin
private const val BODY_MARK = "---- 正文 ----"
fun bodyOf(raw: String): String {
    val i = raw.indexOf(BODY_MARK)
    if (i < 0) return raw.trim()
    val rest = raw.substring(i + BODY_MARK.length)
    val media = rest.indexOf("---- 媒体 ----")
    return (if (media >= 0) rest.substring(0, media) else rest).trim()
}
```

| 边界 | 推演结果 | 判定 |
| --- | --- | --- |
| 无 `---- 正文 ----`（人工放入的纯文本 / 旧版无头 txt） | 走 `trim()` 返回全文，一个字节不丢 | 合理（兼容面） |
| 有正文、有媒体段 | 只取两标记之间，URL 不混入正文 | 合理（`bodyStripsRealExportHeader` 已锁） |
| 正文为空（`---- 正文 ----\n\n`） | `rest.trim()` = `""` → 标题只有"昵称 · 日期"、详情走 `ifBlank` 兜底 | 合理 |
| 正文里出现 `----`、`---- 图片 ----` 等 | 不是精确标记，`indexOf` 不命中，原样保留 | 合理 |
| 正文里恰好含 `---- 正文 ----` | 取**第一个**（真头）之后全部，正文里的该串作为正文内容保留 | 正确（不会二次切） |
| 正文里恰好含 `---- 媒体 ----` | **会被误截断**在该串处 | 观察项（见下），现实概率极低 |
| 空文件 / 读失败 | `readText` 返回 `""` → `bodyOf("")` = `""` | 不崩 |

两处不改判的观察：

1. **正文含字面 `---- 媒体 ----` 会被截断**：`renderText` 自己用同一串做媒体分隔，用户动态正文里若真写了这行，后半段会丢。导出侧没有转义机制，预览侧无法区分"真分隔符"与"正文内容"；即使改成 `lastIndexOf` 也会在"正文含该串 + 有媒体段"时切错。属格式本身的固有歧义，不是本轮引入，且可见失败是"正文少半段"而非错乱/崩溃。**记观察，不构成必修。**
2. **`trim()` 会吃掉正文首尾空白**：列表首行判空需要它；代价是正文开头有意留的空行/缩进看不到，可接受。

[DONE C2]

## C3 崩溃修复 —— **PASS（当前形态确无越界；3 类脏名均被挡）**

当前实现（:92-98）顺序正确：

```kotlin
if (!img.name.startsWith(prefix)) return@filter false   // 先判，短名在这里就出去
val seq = img.name.substring(prefix.length).substringBefore('.')
seq.isNotEmpty() && seq.all { it.isDigit() }
```

| 输入（snsId=123，prefix=`img_123_`，长度 8） | 路径 | 结果 |
| --- | --- | --- |
| `a.jpg`（长 5 < 8） | `startsWith` 为 false，**不进** `substring` | 不抛异常，被排除 |
| `img_123_`（longer? 等于前缀，ext 为空） | 更早被 `extOf` ∉ IMAGE_EXTS 过滤 | 不入列 |
| `img_123_.jpg`（空序号） | `seq=""` → `isNotEmpty()` false | 排除（单测 `emptyImageSequenceIsRejected` 锁） |
| `img_123_abc.jpg` | `all{isDigit()}` false | 排除（单测 `nonNumericImageSequenceIsRejected` 锁） |
| `img_1234_0.jpg`（串图） | 前缀第 8 位 `_` vs `4` 不匹配 | 排除（单测 `imagePrefixMustHaveTrailingUnderscore` 锁） |
| `img_123_10.png` | `seq="10"` | 命中 |

**越界可证性**：若把 `substring` 挪回 `startsWith` 之前，`"a.jpg".substring(8)` 必然抛 `StringIndexOutOfBoundsException`（`begin 8 > end 5`）。`shortImageNameDoesNotCrashScan`（:172-182）把 `a.jpg` 放进目录并断言只认 `img_123_0.jpg`，该变异下测试会以异常失败而非断言失败 —— 是**真回归锁**，不是恒真断言。

小注（不影响判定）：主会话记录的变异报错文案 `Range [8, 5) out of bounds` 是 `StringBuilder`/`substring(begin,end)` 家族的措辞；`String.substring(8)` 在 JVM 上通常报 `begin 8, end 5, length 5`。文案形式有出入，但"短名 + 先截图 ⇒ 必抛"的因果成立，测试也确实会红。

另：序号校验用的是 `Char.isDigit()`（接受 Unicode 数字），比 `Regex("\\d+")` 略宽松。导出侧文件名恒 ASCII，实际无差；仅在人工塞入阿拉伯-印度数字文件名时会多认一张，属极边缘。

[DONE C3]

## C4 建议项无回归 —— **PASS（三种情况全对；无死循环；改动不外溢）**

### 4.1 `displayUser`（:46-57）

| 目录名（`userDir`） | 实际分支 | 输出 | 判 |
| --- | --- | --- | --- |
| `unknown` | 首行短路 | `未知用户` | 对 |
| `张三(wxid_a)` | `endsWith(")")` + `lastIndexOf('(')`=2>0 | `张三` | 对，wxid 不外露 |
| `张(三)(wxid_a)`（昵称含括号） | 最后一个 `(` 在 `(wxid_a)` 前 | `张(三)` | 对（上一轮 `substringBefore` 会截成 `张`，已修） |
| `wxid_only`（导出时无昵称） | 不以 `)` 结尾 → `startsWith("wxid_")` | `未知昵称(wxid_only)` | 对（§〇：不裸报 id） |
| `张三`（只有昵称） | 两分支都不进 | `张三` | 对 |
| `(wxid_a)`（手工建目录） | `lastIndexOf('(')`=0，`i > 0` 不成立 → 落到 `startsWith("wxid_")` 为 false | 原样 `(wxid_a)` | 边缘漏网：会带出 wxid。导出侧 `userDir` 不可能产出该形态（昵称空时直接落 `wxid_a`），不阻塞 |

### 4.2 `readText` 循环读满（:142-155）

```kotlin
while (off < buf.size) { val n = ins.read(buf, off, buf.size - off); if (n <= 0) break; off += n }
```

- `FileInputStream.read(b, off, len>0)`：读到 EOF 返回 `-1`，正常返回 `>0`，**不会返回 0**（`len` 恒 > 0，因为 `off < buf.size`）⇒ `n <= 0` 只在 EOF/异常时成立，**无死循环**。
- `off` 单调递增且上界 `buf.size`，最坏 64KB 循环，退出条件双保险。
- 读满后 `String(buf, 0, off, UTF_8)`：`off == 0` 走 `""` 分支，不会把 64KB 零字节转成 NUL 串（上一轮担心的假绿形态已被代码本身排除）。
- 编码与导出侧一致：`MomentsExport.kt:856` 用 `File.writeText(...)`（默认 UTF-8），预览按 UTF-8 解，中文不乱码。
- 已知残留：截断点落在多字节中间时末尾出现 1 个 `�`（上一轮已判可接受，导出正文正常远小于 64KB）。

### 4.3 `AbsListView.LayoutParams` 覆盖（:205-210）

- `Rows.baseRow` 确实自带 `LinearLayout.LayoutParams`（Rows.kt:51-54），而 `ListView.setupChild` 会**无条件** `(AbsListView.LayoutParams) child.getLayoutParams()` ⇒ 不换必 `ClassCastException`。覆盖为 `AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)` 正确：宽 MATCH_PARENT 经 `getChildMeasureSpec` 得 EXACTLY 可用宽，高 WRAP_CONTENT 走 UNSPECIFIED 自适应行高。
- 影响面：`row` 是 `getView` 内新建的局部 View，只交给本页 ListView ⇒ 不污染 `Rows` 的其它调用点（`Rows.link` 的返回契约未改，其它页面照旧把它塞进 LinearLayout）。
- 提醒（非缺陷）：`getView` 忽略 `convertView`，每行重建；ListView 固定 0.48 屏、行数正常时无感，千条级滚动会有额外分配。属性能观察项，上一轮已记。

### 4.4 Rows.kt 接线复核（diff 实读）

- `extraButtons` 默认 `emptyList()`，全仓仅 PATH 一处实参（grep 命中 :326/:368/:398/:426，无第二个调用点）⇒ NUMBER/TEXT/TIME 行为与改前一致。
- SAF 按钮由 `{ … }` 改 `{ _ -> … }`，函数体逐字未变 ⇒ 等价。
- `val current = edit.text…` 在 `dismiss()` **之前**快照；`extraButtons[i]` 与 `extraBtns` 同序生成，文案/动作不错配。
- 空输入回落 kv 已保存路径：代码 `overridePath?.takeIf { it.isNotBlank() } ?: Kv.getString(...)`（页面 :166-167）与 Rows 新注释"输入为空时预览页回落到 kv 里已保存的路径"**一致**（上一轮建议 4 的文案不符已消除）。
- 预览走 `Panel.push`，与 input dialog 不同 window，`push` 内部 post ⇒ 不与 `dismiss` 抢帧。

[DONE C4]

## C5 只读性 —— **PASS（修复只加了纯函数与只读读文件，写面未扩大）**

对全文做写操作静态检索：

```
grep -nE "Kv\.(put|remove|edit)|delete|mkdir|renameTo|createNewFile|writeText|writeBytes|sendBroadcast|startActivity|startService|\.put\("
→ NO-WRITE-HIT
```

补充检索：`MomentsExport\.` / `GroupDb` / `SnsIndex` 在页内 **0 命中**，`Kv.` 仅 :167 一处 `getString`。

| 面 | 实际 | 结论 |
| --- | --- | --- |
| kv | 只 `Kv.getString(Keys.MOMENTS_EXPORT_PATH)` | 不写 |
| 文件 | `File.listFiles` / `inputStream().use{read}` / `BitmapFactory.decodeFile` | 只读不改 |
| 导出/清库/广播 | 无引用 | 不触发 |
| 唯一写动作 | `LogX.i(...)`（:253） | 只进模块环形日志 |

上一轮"点穿整页不改用户目录一个字节"的硬前提**未被修复动作破坏**；`bodyOf` / 循环读都是纯函数与只读 IO。

[DONE C5]

## C6 单测强度 —— **PASS（13 例无假绿；1 条 P2：头部 fixture 手抄而非 `renderText` 生成）**

`@Test` 实数 = **13**（与主会话声明一致）。逐例对表：

| # | 用例 | 锁住的行为 | 修复点 | 判定 |
| --- | --- | --- | --- | --- |
| 1 | `scanMissingRootReturnsExistsFalse` | 目录不存在 → exists=false / 空表 / 0 计数 | — | 有效 |
| 2 | `scanReadsNestedStructureAndNegativeSnsId` | 两层结构、负 snsId、`displayUser`、无标记纯文本回退 | #1 回退分支 | 有效（无头 txt 属真实兼容场景） |
| 3 | `imagePrefixMustHaveTrailingUnderscore` | `img_12_0` 不串给 `snsId=1`、`img_1_10.png` 命中 | 前缀守卫 | 有效（主会话变异 `expected 2 was 3` 指向此例） |
| 4 | `skipsUnrecognizedTxtWithoutCrashing` | 脏 txt 只计数；合法无图 → `无图` | — | 有效 |
| 5 | `onlyImageExtensionsCount` | `.tmp` 不算图 | — | 有效 |
| 6 | `multipleUsersAndDaysAreAllScanned` | 多用户多日期全扫 | — | 有效 |
| 7 | `bodyStripsRealExportHeader` | **P1 主锁**：正文精确等于标记之后、媒体 URL 不进正文、title/summary 不含 `snsId` | #1 | 有效（见下"强度"） |
| 8 | `bodyWithoutMarkerFallsBackToWholeText` | 无标记 → `trim()` 全文 | #1 回退 | 有效 |
| 9 | `emptyImageSequenceIsRejected` | `img_1_.jpg` 不入列 | #2 空序号 | 有效（删 `isNotEmpty()` 即红） |
| 10 | `nonNumericImageSequenceIsRejected` | `img_1_abc.jpg` 不入列 | #2 数字校验 | 有效（上一轮"删数字校验仍全绿"的缺口已补） |
| 11 | `shortImageNameDoesNotCrashScan` | `a.jpg` 不再越界 | #6 崩溃 | 有效（变异时以异常红，非断言红） |
| 12 | `textReadIsCappedForSafety` | 上限 65536 + **无 `\u0000`** | #5 弱断言 | 有效（`String(buf)` 变体现在会被 NUL 断言抓住） |
| 13 | `displayUserStripsWxidAndKeepsBracketNick` | 含括号昵称只剥 `(wxid)` / 裸 wxid 标注 / `unknown` | #3 | 有效（三种情况全覆盖） |

**为什么不是假绿：**

- 第 7 例用 `assertEquals(精确字符串)`，不用 `contains`；并额外断言 `titleOf` **endsWith** 正文、`summaryOf` 含正文、两者都不含 `snsId`、正文不含 `qpic.cn`。实现若"只剥 `---- 正文 ----` 不截媒体"，该例同时失败 —— 一个用例锁了三件事，仍非恒真。
- 第 12 例两条断言互补：长度锁上限、NUL 锁"补零式实现"；`huge` 全 ASCII，不会被 `trim()` 意外缩短。
- 第 9/10 例各自只改一个变量（唯一差异是脏图名），实现只要少任一守卫即红 —— 上一轮指出的"数字校验无独立用例"已闭合。
- `mk` 的 `dir.exists() || dir.mkdirs()` 处理了二次 `mkdirs()` 返回 false，不会偶发假红。

**P2（建议，不阻塞）：头部 fixture 是手抄的，不是 `MomentsLogic.renderText(...)` 生成。**
第 7 例 :117-126 把 5 行头逐字写在测试里；当前与 `renderText`（:960-988）**逐字一致**（`fullTime` 格式 `yyyy-MM-dd HH:mm`、第 4 行 `类型=1 来源=2 localFlag=50`、两个标记串均一致），所以现在能真实复现。但它锁的是"bodyOf 对这个手抄串的行为"，锁不住"`renderText` 与 `bodyOf` 的契约"：将来若有人改 `renderText` 的标记文案（如 `== 正文 ==`）或行序，**13 例仍全绿**，而真机又将回到"每行 `snsId=`"—— 与上一轮 P1 同型的假绿通道只被收窄、未关死。`MomentsLogic` 零 Android 依赖（文件头 :16 明确禁止 import android.*），测试里可直接 `MomentsLogic.renderText(Item(...), ZoneId.of("Asia/Shanghai"))` 造 fixture，成本极低。上一轮"最小改法"原文就要求用 `renderText` 生成，此项**未完全落实**。

**其它覆盖缺口**（均低危，不阻塞）：正文为空时的标题不出现悬空分隔符（无断言，代码正确）；正文含字面 `---- 媒体 ----` 的截断行为（无断言）；同目录同 id 重复 txt（上一轮建议 5，仍未处理，会出两条同 id 行）。

[DONE C6]

## C7 档位 / 分包 / 红线 —— **PASS（改动面未扩大，仍 0 实现 lane）**

`git status --porcelain` 实读：

```
 M docs/派发审计台账.md
 M wxgroup/app/src/main/java/com/lx/wxgroup/ui/Rows.kt
?? docs/_moments_preview_review.md
?? wxgroup/app/src/main/java/com/lx/wxgroup/feature/MomentsExportPreviewPage.kt   ← 功能文件 ×1
?? wxgroup/app/src/test/java/com/lx/wxgroup/feature/MomentsExportPreviewTest.kt   ← 测试，不计功能文件
```

- **功能文件 = 1**：本轮修复全部落在既有的 `MomentsExportPreviewPage.kt`（220 → 268 行）内，**没有新增第二个功能文件**，`MomentsLogic.kt`、`MomentsExport.kt` 均未改（`git status` 无 M）⇒ 修复是收敛的，没有"为了修预览去改导出侧"的越界。
- **Rows.kt 仍是共享文件接线**（形参单→列表 + PATH 挂第二按钮），按 §四① 接线不计数。
- **0 实现 lane 合法**，台账理由仍成立；复核 lane = 1（本轮 = 复验动作本身）。
- **档位 = Flash**：修复内容 = 加纯函数 `bodyOf` + 调整过滤顺序 + 改 `displayUser` 分支 + 换布局参数类型 + 补单测 ⇒ 按现成判据写代码，无 Hook/反射/判据设计/并发时序，不落 Pro。
- **红线**：本轮 0 次 gradle、0 次 adb、0 次装机、0 处源码/台账/开关改动，唯一写 = 本文件。主会话侧"只改 1 个功能文件 + 1 个测试 + 接线"也与台账一致。

两条文档级小瑕疵（不影响合规判定）：

1. 台账仍写"220 行 / 118 行"，实测 `268 / 209`（修复后未回填）。属记录滞后。
2. 台账"修复（P1 + 建议 1/2/3/4/5）"中，建议 4 的实际处理是**把注释改成与行为一致**（空输入回落 kv），并未按原建议加 toast/禁用按钮。修复说明本身写的就是"注释改准确"，没有虚报；用户侧仍有"空输入静默预览上次路径"的行为，但页面首行 `导出目录：$path` 会把实际路径摊开，可自证看的是哪一份，故不构成"读错数据"。

另需说明的可验证性边界：`MomentsExportPreviewPage.kt` 与测试文件均为**未跟踪新文件**，无 git 基线 ⇒ 无法用 diff 核对"修复前"形态；C3 的两处崩溃修复只能按当前代码判定"现在是对的"，不能独立证明"曾经错过"。这不影响 GO —— 判据是当前形态是否安全。

[DONE C7]

---

## 总判 —— **GO**

P1 已真修：正文在数据入口被剥出，`titleOf` / `summaryOf` / 详情三处同源；按 `renderText` 真实头格式推演，列表首行即"昵称 · 日期 · 正文首句"，上一轮"每行 `snsId=…`、正文不可见"的形态消失。两处崩溃级问题（短图片名 `substring` 越界、`AbsListView` 强转）在当前代码里均已被正确规避，且各有独立回归用例。只读性、接线等价性、档位/分包/红线均无回归。

**未发现必修项。** 下列为建议/观察，可与后续批次一并处理：

| 级别 | 事项 | 说明 |
| --- | --- | --- |
| P2 | 头部 fixture 手抄而非 `MomentsLogic.renderText(...)` 生成（C6） | 当前逐字一致，但 `renderText` 改标记文案时 13 例会全绿而真机复发 P1 同型问题；建议第 7 例改为调用 `renderText` 造 raw |
| P3 | 正文含字面 `---- 媒体 ----` 会被截断（C2） | 格式固有歧义，表现为"正文少半段"，不崩不错乱 |
| P3 | `(wxid_a)` 形态目录名会带出 wxid（C4.1） | 导出侧不可能产出，仅手工目录 |
| P3 | `getView` 忽略 `convertView`，每行重建（C4.3） | 千条级滚动有额外分配，正常量级无感 |
| 观察 | 主线程 `scan` + 详情逐张解码（上一轮建议 6） | 未改；装机后记录"点预览 → 列表出现"耗时，>500ms 再考虑挪后台 |
| 观察 | 同目录同 id 重复 txt 会出两行（上一轮建议 5） | 未处理，不影响正确性 |
| 文档 | 台账行数 220/118 未回填为 268/209 | 记录滞后，不影响判定 |

**装机后一条可自证的判据**：点「预览已导出内容」，列表第一行应为「昵称 · 2026-xx-xx-xxxx · 正文首句」，点开详情第一行是正文而不是 `snsId=` —— 这是本轮 P1 修复的直接可见证据。

[DONE ALL]
