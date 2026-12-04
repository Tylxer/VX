# R101 复核结论

> **只读复核声明**：本轮仅执行 `git diff` / `grep` / `sed` 读文件，**未修改任何文件、未运行 gradle、未使用 adb、未 commit**。
> 复核范围：`wxgroup/app` 未提交改动（7 文件，+129/−29）。行号基于当前工作区。

## 判定：GO

无阻断项。4 处改动语义正确、无新增失败路径；有 8 条观察项（含 1 条注释与实现不符、3 条 P2-8 顺带的行为变化），均不阻断。

## 逐项

### A. P2-8 语义等价性 —— PASS（有 3 处非目标行为变化）

新 `wxidFromDirName`（`MomentsLogic.kt:274-281`）+ `isWxidShaped`（`:284-292`）vs 旧 `ACCOUNT_ID=[A-Za-z0-9_-]{3,64}`：

| 输入 | 旧 `accountKeyOf` | 新 | 结论 |
|---|---|---|---|
| `张三(wxid_a)` / `张(三)(wxid_a)` | `wxid_a` | `wxid_a` | 等价 |
| `张(三)`（括号内 1 字） | `张(三)` | `张(三)` | 等价（旧不匹配→返回自身，已确认） |
| `A(2024)` / `张三(123456)` | `2024` / `123456` | 自身 | **目标修复**（`isWxidShaped` 要求含字母，`:291`） |
| `unknown` / `""` / `李四` / `手写目录` | 自身 | 自身 | 等价 |
| `未知用户(unknown)` | `unknown` | `未知用户(unknown)` | **非目标变化①**：新增 `inner != UNKNOWN_USER`（`:280`） |
| `" 张三(wxid_a)"`（首尾空格） | 带空格原串 | `wxid_a` | **非目标变化②**：新增 `.trim()`（`:274`、`:279`） |
| `(wxid_a)`（左括号在 0 位） | `wxid_a` | `(wxid_a)` | **非目标变化③**：新增 `open <= 0`（`:278`） |

①②③ 都是「更保守/更干净」的方向：① 与 `MomentsLogic` 侧「unknown 不参与整理」口径统一（`MomentsLogic.kt:186`），②③ 只影响手改/异常目录名。无输入出现「应当合并却被拆开」或「应当拆开却被合并」的错误方向 ⇒ PASS。

### B. `accountKeyOf` 调用点 —— PASS

全仓仅 1 个生产调用点：`MomentsExportPreviewPage.kt:162`（`scan` 里按目录算一次），结果只作 `Moment.accountKey` 字段（`:185`）→ `groupByUser` 的 `groupBy{ it.accountKey }`（`:218`）。**不参与任何路径拼接**，键变了只影响分组，不影响读写盘。

`groupByUser` 的「同名不同 wxid 退回 `昵称(wxid)`」兜底（`:232-238`）不受影响：兜底判据是 `clash[displayUser] > 1 && userDir != displayUser`，与键的来源无关；新语义下 `A(2024)`/`B(2024)` 键不同、`displayUser` 分别为 `A`/`B`，本就不撞名；`张(三)`/`张(四)` 键不同但 `displayUser` 同为 `张` → 仍正确退回全名。唯一弱化点见 O-1。

### C. P2-5 顺序正确性 —— PASS

① `closePlaying()`（`MomentsExportPreviewPage.kt:470-474`）**先** `playingDialog = null` 再 `dismiss()`；旧 dialog 的 `OnDismissListener`（`:600`）判据是 `playingDialog === dlg`（`dlg` 为**被捕获的旧实例**），此刻 `playingDialog==null` ⇒ 不误清新 dialog。即使 `Dialog.dismiss()` 的 dismiss 回调经 Handler 异步派发、晚于 `:603` 的赋值，比较对象仍是旧实例 ⇒ 依然不误清。**PASS**。
② `Panel.closeInternal()`（`Panel.kt:225-231`）回放钩子 → `closePlaying()` → `dismiss()`，**不回调 Panel** ⇒ 无递归；`openInternal` 开头（`Panel.kt:135`）走同一路径，重开面板时释放播放器属预期（`:120` 注释已声明）。`closeHooks.toList()` 快照（`:227`）也挡住了钩子内再注册的 CME。
③ `panelCloseHook` 是 `private val`（`:477`），object 内单实例，`===` 去重（`Panel.kt:124`）真实生效；钩子永不移除，最多 1 条。

### D. P2-5 残留泄漏路径 —— PASS（范围可接受）

`MomentsExportPreviewPage.kt` 中静态持有的 Dialog 只有 `playingDialog`（`:462`）。`showDetail`（`:480-530`）、`showBigImage`（`:533-550`）的 `dlg` 是局部变量，**不构成静态长期泄漏**（Activity 销毁后可 GC），但面板关闭时它们不会被 dismiss ⇒ 可能留下孤儿窗口/`WindowLeaked`。这是 R101 之前的既有行为，且与「音频继续播」不同（无重资源），本轮不收口可接受。另：`showDetail` 新增 `closePlaying()`（`:480`）顺手修掉了「详情弹出时播放器还叠在上面」的隐患。

### E. P2-1 游标数学 —— PASS

`txtCleanStart`（`MomentsLogic.kt:301-308`）：
- `n<=0` 先返回 0（`:302`）；`saved==null`/`""`/`"abc/def"` → `toIntOrNull()` 为 null → 0（`:304`）。
- `total==n` → 原值；否则 `start % n`（`:306`）；末行 `coerceIn(0, n-1)`（`:307`）⇒ 恒在 `[0,n-1]`。`n=1` 时 `coerceIn(0,0)` 合法。
- 负值（`"-5/100"`）也被 `coerceIn` 夹到 0。

`nextTxtCleanCursor`（`:311-315`）：`((start+scanned)%n+n)%n` 恒非负，`start+scanned>=n` 正确回绕；`n<=0` 返回 `""`（实际调用点 `n>=1`，永不写空）。

写回位置在 `while` **之后**（`MomentsExport.kt:926`，循环 `:919-925`）⇒ `scanned` 是真实值；整段在 `if (!stop && legacyTxts.isNotEmpty())` 内（`:911`）⇒ `stop==true`（空间 abort）确实不写，不会跳过未扫文件。`cleanLegacyTxt` 整体 `runCatching` 兜底（`:1021-1044`）⇒ 循环不会因单文件异常中断导致 `scanned` 失真。

### F. P2-1 有无新失败 —— PASS

- `Kv.getString/putString` 是 SQLite 单行读写（`GroupDb.kt:917-931`），每轮各 1 次；导出跑在独立 `Thread`（`MomentsExport.kt:572-580`，非主线程、无 Looper），且同函数内 `MOMENTS_LAST_EXPORT_AT` 早就在同一线程同一路径上读写（`:547`、`:951`）⇒ 代价特征完全一致，无新增风险。`Keys.MOMENTS_TXT_CLEAN_CURSOR` 未登记进 `Prefs.ALL`，`Prefs.defaultOf` 对未登记 key 返回 `""`（`Keys.kt:718`）⇒ 不会抛。
- `runs` 未变成死变量：`:759` 自增、`:1967` 仍打进状态串。

### G. P2-3 —— PASS（但该改动实质是 no-op）

`accountDir` 的 `nameOk = remarkClean.isEmpty() || r.dir.name == wantName`（`MomentsLogic.kt:376`）+ `if (... && r.mergeOk && nameOk)`（`:377`）：
- 「目标名已被占」⇒ `dir=keeper`、`keeper.name != want`、`remarkClean` 非空 ⇒ **`nameOk=false` ⇒ 不写缓存**。不会写入名字错误的缓存项。
- 改名失败同理：`hasRemark` 为真 ⟺ `remarkClean` 非空，失败必返 `keeper`（名字 != want）⇒ `nameOk` 恒 false。**⇒ `ok && renamed`（`:422-423`）对缓存决策没有额外作用**（`mergeOk` 只在 `:377` 被读，见 grep）。
- `renameTo` 抛异常：`runCatching { ... }.getOrDefault(false)`（`:434`）覆盖 Throwable（含 SecurityException）。

### H. 单测强度 —— PASS（3 条用例可杀死关键变异；有 2 处未覆盖）

1. `accountKeyOfRejectsPureNumberBracket`：
   - 变异 `isWxidShaped` 末行 `return s.any{字母}` → `true`（恢复旧正则语义）⇒ `A(2024)`→`2024` ⇒ **红**。
   - 变异删 `inner != UNKNOWN_USER`（`:280`）⇒ `未知用户(unknown)`→`unknown` ⇒ **红**。
   - 变异 `accountKeyOf` 改 `= userDir`（永不反解）⇒ `张三(abc-123)`→全名 ⇒ **红**。
   - 杀不死：`open <= 0` → `open < 0`（无输入覆盖），即 O-3 那类变化无护栏。
2. `txtCleanStartHandlesDirtyAndStaleCursor`：
   - 变异 `start % n` → `0`（丢游标）⇒ 第 6 条 `2000/3000,n=1500` 期望 500 ⇒ **红**。
   - 变异删 `coerceIn` ⇒ `500/100`→500 ⇒ **红**。
   - 变异删 `if (n<=0) return 0` ⇒ `n=0` 时 `coerceIn(0,-1)` 抛 `IllegalArgumentException` ⇒ **红**。
   - 杀不死：`if (total == n) start else start % n` 改成恒 `start % n` ⇒ 全绿（该分支对 `start<n` 数学等价，属冗余而非漏洞）。
3. `nextTxtCleanCursorAdvancesAndWraps`：
   - 变异去掉 `% n` ⇒ `(0,2000,2000)`→`2000/2000` ⇒ **红**。
   - 变异 `n<=0` 返回 `"0/0"` ⇒ **红**。
   - 杀不死：去掉 `+n)%n`（非负输入等价，纯防御）。

**未覆盖**：`MomentsExport.kt:917-926` 的调用点（「扫描后才写」「`stop` 不写」）无单测——把 `putString` 挪到循环前、或删 `!stop` 都不会有测试变红。风险低（两行直白代码），建议后续把「读-推进-写」收成一个纯函数以便测试。

## 观察项（不阻断）

- **O-1** `未知用户(unknown)` 不再与名为 `unknown` 的目录合并（旧→新）。若两种目录同时存在，列表会出现两行「未知用户」，其中一行因撞名兜底显示为原始目录名 `未知用户(unknown)`。语义上更安全（不把两个不同目录当成同一人），但与「少一行更好看」相反，且是本轮目标之外的变化——已由新用例固化，若产品侧不接受需另行决策。
- **O-2** 新判据对目录名/括号内容做 `trim()`：`" 张三(wxid_a)"` 从「自身为键」变成「`wxid_a` 为键」。属改善，但与旧行为不同，未单测。
- **O-3** `(wxid_a)`（左括号在 0 位）不再被反解，旧代码会取 `wxid_a`。极不可能出现的目录名，无风险。
- **O-4** P2-3 的注释「不把它算成整理失败（否则每次都在重试同一件事）」与实现不符：因为 `nameOk` 仍为 false，**缓存依旧不写、每次调用仍会全量 `listFiles`**（与 R101 前一致，无回归）。建议把注释改成「不改变缓存行为，只为统计口径」或直接回退该改动（当前是冗余安全网）。
- **O-5** P2-1 游标是**下标**语义，依赖 `scanExportedIds` 收集顺序（`listFiles()` 顺序），Java 不保证跨轮稳定；且 `SCAN_MAX_IDS=20000`（`MomentsExport.kt:226`）会截断超大盘。⇒ 覆盖是「多轮趋近完整」而非硬保证。与旧实现同性质，持久化后跨冷启也一样，属可接受。
- **O-6** `MomentsExportPreviewPage.kt:145` 的 KDoc 链接 `[MomentsLogic.isWxidShaped]` 指向 `private` 函数，dokka 会报未解析链接（不影响编译）。建议改成文字「`MomentsLogic` 内部判据」。
- **O-7** `Panel.closeHooks` 只增不减：当前唯一注册点是 `val` 单例（最多 1 条），若未来有人传 lambda 字面量，`===` 去重失效会累积。建议在 `addCloseHook` KDoc 里显式要求「必须传 `val` 持有同一实例」（现在只在调用点注释）。
- **O-8** P2-5 只覆盖播放器弹窗；`showDetail`/`showBigImage` 的 Dialog 在面板关闭时仍是孤儿窗口（见 D）。若要彻底收口，可复用同一 `closeHooks` 机制持有一个「当前详情弹窗」引用。
