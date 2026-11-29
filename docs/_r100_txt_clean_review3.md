# R100 复验结论（第三轮）

**判定：GO**
（前一轮三个阻塞项 A / B / P2-3 均已按建议改对，算术与护栏逐条复核无洞；本轮新增 C 剥粘连链接、D 目录整理
功能成立、**不会把别人的文件搬错目录**。附 **2 条 1 行加固（P1）**，都在磁盘写路径上，建议同轮带上再打包；
以及 6 条 P2。**不阻塞**。）

复核范围：`MomentsExport.kt`（清洗块 `:911-928`、tidy 块 `:933-936` + `tidyAccountDirs:975-996`、
`cleanLegacyTxt:1005-1026`、`scanExportedIds:1037-1066`、`nameOf:1075-1088`）、
`MomentsLogic.kt`（`wxidFromDirName:273-287`、`accountDir:303-352`、`resolveAccountDir:358-395`、
`bodyForExport:1311-1317`、`stripInlineMediaUrl/trimPbNoise:1338-1353`、`stripLinksInExportedText:1374-1391`）与
对应单测（`:1091-1100`、`:1256-1283`、`:1290-1302`）。R99 部分只读不改。
全程静态阅读：**未跑 gradle、未碰 adb、未改源码**（"1328 例 0 失败 / 变异 2 处有效 / 真机 scanned=16
changed=14" 三条证据引用自主会话，未独立复现）。行号以当前工作区为准。

---

## 一、上一轮三个阻塞项的复核

| 项 | 结论 |
|---|---|
| **A** 轮转起点 | **已修，算术正确**（进程内收敛；跨进程重启不收敛，见 P2-1） |
| **B** sink 不受 cap | **已修，语义与内存都在可接受范围** |
| **P2-3** 无条件打日志 | **已修**（`scanned>0` 即打；`n==0` 仍静默，见 P2-3 后注） |

### A `MomentsExport.kt:916-927`

```kotlin
val round = (runs.get() - 1).coerceAtLeast(0L)
val start = ((round * CLEAN_TXT_PER_RUN) % n).toInt()
while (k < n && k < CLEAN_TXT_PER_RUN) { legacyTxts[(start + k) % n]; k++ }
```

- `n < CLEAN_TXT_PER_RUN`：`k < n` 先停 ⇒ 恰好扫 `n` 个、`(start+k)%n` 在 `k<n` 内严格互异，**不会重复扫同一个**。
  `n == CLEAN_TXT_PER_RUN`：一轮扫完整列表，`start` 恒 0，也无重复。✅
- `round` 何时为 0：`runs.incrementAndGet()`（`:759`）在 5 个 `bail()` 之后，只有**真正跑完整轮**才 +1
  ⇒ 首个完整轮 `round=0`、`start=0`，正确。早退轮不推进 `round` 也不会错位（`legacyTxts` 那轮根本没生成）。
- 除零：`n` 来自 `legacyTxts.size`，外层 `isNotEmpty()` 已排除 0。✅
- 溢出：`round` 为 Long，`Long*Int` 再取模，无溢出路径。✅
- **覆盖率**：`start` 每轮前进 `2000 % n`，故 `n=2500` 时序列 0,2000,1500,1000,500 ⇒ 5 轮覆盖全部；
  `n=4000` 时 0,2000 交替 ⇒ 2 轮覆盖全部。**只要进程活着，任何 n 都收敛**（每 ±2000/轮 的最大周期为 `n/gcd(n,2000)` 轮）。
- **不收敛的唯一路径**：进程重启 ⇒ `runs` 归零 ⇒ 回到 `start=0`。见 P2-1（注释里「最多多扫一遍」这句是不准确的）。

### B `MomentsExport.kt:1037-1066`

- `outFull` 只封顶 `out`，`txtSink?.add(k)` 在 `if (!outFull)` 之外 ⇒ sink 收全量。✅
- `out.size` 仍恰好封顶 20000（第 20000 个加入后置 `outFull`），与旧版 `return out` 的**结果集逐元素一致**；
  第三个调用点（`:2084`，默认 `txtSink=null`）输出不变 ⇒ 无回归。✅
- 遍历成本：移除提前 `return` 后每轮走完整棵树；`guard` 数的是**出栈目录**（`guard<200_000`），
  导出树是「账户目录/日期目录」两级，几万文件也只有几千个目录 ⇒ guard 不会被触发，也不会保护「单目录几十万文件」，
  但这不是本产品形态。全树 DFS ≈ 20k 次 `listFiles` 条目，毫秒级。✅
- 内存：`legacyTxts` 每轮新建，2 万个 `File` ≈ 16B 头 + 一个 ~100 字符 path String（≈240B）≈ **5–6MB**，
  外加 `exported` 的 2 万个 boxed Long（≈0.6MB）。对微信进程可接受，但**每轮全量重建**有 GC 抖动（P2-5）。

### P2-3

`:926-927`：`scanned>0` 即打，`changed=0` 也有日志 ⇒ 「洗完了」与「没轮到」可通过 `total/start` 区分。✅
（`legacyTxts` 为空时整块不执行、无日志 —— 盘上本来没有 txt，可接受；但「扫盘失败 ⇒ 空列表」与「本来没有」
仍不可分，属既有观测盲区，记 P2-6。）

---

## 二、必查项逐条

### 1. D 会不会误伤用户目录 —— **不会搬错人；但两条低概率路径会改/造目录（P1-1 / P1-2）**

**先说结论性的三条**（问题问得最尖的三个点）：

1. **`nameOf` 查不到人时（`nick=(null)`）会不会把 `昵称(wxid)` 改名成 `wxid`？——不会。**
   `accountDir:318` 的 `wantName = userDir(remarkClean.ifEmpty { displayName }, w)`，`nick=null` 时 `want = wxid`；
   但改名只走 `renameToRemarkName(keeper, want, hasRemark = safeName(remark).isNotEmpty())`（`:394`），
   `remark=null` ⇒ `hasRemark=false` ⇒ 原样返回（`:404`）。`userDir(null,w)` 确实等于纯 wxid，但它只影响
   **选主**（`pickKeeper` 优先名字等于 `want` 的那个）和**新建**（`owned.isEmpty()` 时），从不单独触发改名。
2. **认错一个目录名会不会把别人的文件搬进这个目录？——只有一种构造成立**：某个**手工目录**的最后一对括号里
   恰好是一个**真实存在的 wxid**（如 `照片(wxid_a)`），且该 wxid 已有账户目录 ⇒ `mergeInto` 会把前者的
   **日期形状子目录**里的文件搬进后者。`isAccountDirOf` 是精确尾部比对（`:257-261`），`老王(wxid_a2)` 不会被
   认成 `wxid_a`，所以**不会串台到别人的账号**。且 `mergeInto` 只在 `DAY_NAME_RE` 命中的子目录内搬、目标存在
   一律跳过（`:452-455`），源目录只有**彻底空了**才删（`:472-473`）⇒ **不丢数据**，最坏是「用户手工目录里的
   日期文件夹被并进账户目录」。概率极低，风险等级 P2（R99 已声明的语义，此处只是扩大了作用对象）。
3. **`UNKNOWN_USER` 过滤够不够？——够。** 双保险：`wxidFromDirName` 已对 `unknown` 返回 null（`:276,280`），
   `tidyAccountDirs:985` 又显式跳过。`未知用户(unknown)` 也因 `inner == UNKNOWN_USER` 被拦。

**但 tidy 把 `accountDir` 的作用面从「本轮导出的 500 行」扩到「根目录下每一个目录」，于是暴露出两个新问题：**

- **P1-1（1 行）tidy 用了 `create=true`**（`:988` 未传 `create`，默认 true）。`accountDir` 只有在
  `owned.isEmpty()` 时才会 `mkdirs`，而 `wxidFromDirName` 与 `isAccountDirOf` 对**规范目录名**必然一致
  （`w` 是 ASCII `A-Za-z0-9_-`，`safeName(w,64)==w`，且 `d.name` 必定以 `"($w)"` 结尾或以 `w` 相等）——
  所以正常路径永远不会造壳。**例外是「非规范但能反解」的名字**，例如 `张三( wxid_a)`（左括号后多一个空格）：
  `inner.trim()` 得到 `wxid_a`，但 `isAccountDirOf` 的 `endsWith("(wxid_a)")` 为 false ⇒ `owned` 为空 ⇒
  `Resolved(File(root,"备注(wxid_a)"))` + `create=true` ⇒ **每轮在根目录造一个空壳，并把它自己当成 keeper**。
  这正是 R99 P0-1「根目录被空壳灌满」的同型缺陷，只是触发条件是手写/第三方创建的目录名。
  **改法：`:988` 加 `create = false`。** 已验证零副作用：`create=false` 时 `accountDir:349` 的缓存条件
  `(create || r.dir.isDirectory)` 仍为真（keeper 本来就存在）⇒ 缓存照写、合并/改名照跑，只是**永不 mkdirs**。
- **P1-2（1 行）DB 未就绪 / 好友不在 `friend_cache` 时 tidy 仍会动盘**（`:986-989`）。`nameOf` → `(null,null)` ⇒
  `want = wxid`（见上条）。若根目录同时有 `wxid_a` 与 `张三(wxid_a)`（早期版本 + 新版并存，正是 R99 要治的形态），
  则 `pickKeeper` 会选**纯 wxid** 那个（`pickKeeper:421` 优先 `name == want`），把 `张三(wxid_a)` 并进去并删除；
  之后即使 DB 恢复、好友**没有备注**，也不会再改名（`hasRemark=false`）⇒ 用户永久剩下一个 `wxid_a` 的目录名。
  **这与 R100b 的目标（让用户看到认得出的名字）正好相反。** 概率：微信启动早期一两轮，或「目录是从别的手机
  拷来的、人早就不在缓存里」。**改法：`:986` 后加 `if (nick == null) continue`。** 目标用户（真机 `listMiss=500`
  那位）在 `friend_cache` 里是有昵称的（只是不在导出名单），故不会削弱 D 的能力。

### 2. D 的执行顺序 —— **顺序不能换，当前正确；`!d.exists()` 必要且足够**

- 顺序：`clean`（`:911-928`）在 `tidy`（`:933-936`）之前。**反过来必坏**：`legacyTxts` 装的是
  `scanExportedIds` 这一趟 DFS 得到的 `File`（旧目录名），tidy 一旦把 `昵称(wxid)` 改名成 `备注(wxid)`，
  所有旧 `File` 的 `parentFile` 失效 ⇒ `readText()` 抛 `FileNotFoundException`，`cleanLegacyTxt` 的
  `getOrElse` 只打一条 `txt clean fail`（每文件一条，会刷屏），且**该轮清洗 0 命中**、`cleaned` 恒 0；
  更糟的是轮转 `start` 照样前进 ⇒ 那一批文件的清洗机会被**吞掉一轮**。当前顺序规避了这一切，✅。
- `if (!d.exists()) continue`（`:983`）：**必要**（快照里被合并搬空/删除的元素若继续跑，会拿着过期的 `d.name`
  重算，`keeper.name != d.name` 恒真 ⇒ 每轮多打一条假的改名日志），**足够**（`dirs` 只含 root 的一级子目录，
  前一个元素被删除/改名不会产生新的未遍历路径；对已被删的 `d` 再调 `accountDir(w)` 也只会返回 keeper，无害）。
- 幂等：`accountDir` 的缓存 + `renameToRemarkName` 的 `keeper.name == want` 短路 ⇒ 稳态下 rename/mkdirs 均为 0 次。

### 3. A 轮转算术 —— 见 §一.A（无重复、无除零、进程内必收敛；重启不收敛记 P2-1）

### 4. B 遍历成本 —— 见 §一.B（全树 DFS 可接受；`guard` 只数目录属既有语义；`legacyTxts` ≈ 5–6MB/轮）

### 5. C 的剥除判据 —— **真机形态覆盖正确；两处取舍可接受，一处可收紧**

`MomentsLogic.kt:1338-1342`：`URL_RE.findAll(text).firstOrNull { looksLikeMediaUrl(it.value) }`。
逐字节核过真机样本：`URL_RE`（`:563`）排除了 `"'()<>\\` 与控制符 ⇒ 在 `…"lhttp://shmmsns.qpic.cn/mmsns/4bmz…/0(`
上匹配到 `http://…/0`（止于 `(`），`hit.range.first` 指向 `h`，前段 `…山脉🏔️"l` 交给 `trimPbNoise` 清成
`…山脉🏔️`。✅ 与用例 `:1260` 一致。

- **「文字 + CDN + 更多文字」后半段被丢**：可接受。微信正文与媒体地址在同一 protobuf 段里时，CDN 恒在**尾部**
  （真机样本即如此）；反过来「正文以 CDN 开头 + 后面还有字」的概率更低，而那条路径的后果是 `(无文字)`
  （`hit.range.first == 0` ⇒ 空串 ⇒ 调用方换占位），属可接受的最坏情况。用户自己粘的 `qpic.cn` 链接会被一起剥，
  但这正是「文字内容不需要链接」的要求，不视为误伤。
- **`trimPbNoise` 会不会吃掉正常结尾**：`tagLike = prev ∈ {'"', '\'', '(', '['}` 且 `last.code in 0x20..0x7E`
  （`:1349-1350`）。汉字/emoji 的 code 均 > 0x7E ⇒ 「正文以 `(好` 结尾」**不会**被吃 —— 这条问对了，
  实际安全。真正会被吃的形态是「正文以 `(`/`"`/`[` + **一个 ASCII 字符**结尾」且紧贴 CDN（如 `2024(1`），
  即 `2024`。考虑到 pb 长度字节确实落在 1..127，这个范围无法再收窄太多；建议只把「结尾」限定为
  `last in 'a'..'z'`（pb 的 varint 长度字节实际观测到的就是 `l`=108），可再降一档误伤面（P2-4，纯优化）。
- 注释与函数声明挤在同一行（`:1344` 末尾 `*/    private fun trimPbNoise`），格式问题，不改也不影响。

### 6. 单测强度 —— **`KeepsTextGluedToLink` 的改动不违背 R99 原意；两处分支无用例**

- `bodyForExportKeepsTextGluedToLink`（`:1091-1100`）从「原样」改成「`看`」：R99 的原意是**「不许把文字整段换成
  `(无文字)`」**（当年就是 `looksLikeUrlOnly` 的 `contains(' ')` 判据会把「看」一起吃掉）。现在的实现是
  「剥链接、留文字」，用例同时钉住了两件事：结果 != `NO_BODY_TEXT`、且 == `看`。**两个要求真都成立**，不冲突。
  ⛔ 但这条用例现在**只**钉 `qpic.cn`，若有人把「留文字」改成「留文字+留链接」，`看` 会变 `看http://…` ⇒ 仍红，OK。
- 等价变异（未覆盖，建议补，均不阻塞）：
  - `looksLikeMediaUrl` 里的 `host == it` 分支（`:1301`）无用例：所有样例都是子域名（`shmmsns.qpic.cn`），
    改成只留 `host.endsWith(".$it")` 仍全绿。
  - `stripInlineMediaUrl` 的 `if (hit.range.first == 0) return ""`（`:1340`）无用例：两条测试路径都是
    「文字在前」，该分支删掉/改成 `return text` 全绿。要钉它需要一个「URL 在前、文字在后」的样本
    （预期 `(无文字)`，同时把上面那条取舍变成**断言**）。
  - `trimPbNoise` 无独立用例：目前只被 `:1261` 间接覆盖，改 `if (r.length >= 2)` 为 `>= 1` 是等价变异。
- **`tidyAccountDirs` 本身零用例**（私有 + 依赖 `GroupDb`），P1-1/P1-2 与 P2-2 的问题都因此没有被测试拦住。
  最低成本做法：把「目录名 → wxid → 是否跳过」抽成 `MomentsLogic` 的纯函数（`tidyPlan(names, resolver)`）再测。

---

## 三、新引入 / 遗留问题

- **P1-1** `tidyAccountDirs:988` 未传 `create = false` ⇒ 非规范目录名（`张三( wxid_a)`）会在根目录造空壳并自我认领。
  1 行修复，零副作用（缓存/合并/改名均照旧）。
- **P1-2** `tidyAccountDirs:986` 未拦 `nick == null` ⇒ DB 未就绪/好友不在缓存时，把 `昵称(wxid)` 并进 `wxid`
  并**永久**失去可读名（无备注就不再改名）。建议 `if (nick == null) continue`。
- **P2-1** 轮转起点不持久化：进程重启 ⇒ `start` 回 0。积压 2 万时单次要连续 10 轮（≈100 分钟不重启）才扫到尾；
  注释「进程重启从 0 开始也无所谓，最多多扫一遍」低估了后果（是「整条扫描重来」）。1 行可解：
  `Kv` 记 `MOMENTS_TXT_CLEAN_ROUND`（或直接持久化 `start`），与 `MOMENTS_LAST_EXPORT_AT` 同一套写法。
- **P2-2** `tidyAccountDirs:990-993` 的计数口径错：多个同 wxid 目录里**因冲突没搬空**的 loser **永远不会被改名**
  （keeper 已占住 `备注(wxid)`），但 `keeper.name != d.name` 恒真 ⇒ **每轮**都打一条
  `dir tidy 旧名 -> 新名` 并计入 `changed`。日志会让人以为改成功了、或以为在死循环。建议按「d 处理后是否消失/
  自身改名」计数，别用 keeper 与 d 的名字差。
- **P2-3** `isWxidShaped` 接受**纯数字/纯符号**（`:284-287`）：`张三(2024)`、`公司(3)` 会被当成 wxid，
  一旦根目录出现 `A(2024)` 与 `B(2024)` 就会被并成一个人。真微信 ID 必含字母，加一条
  `s.any { it.isLetter() }` 可整类消除（`abc-123`、`wxid_a` 不受影响，现有用例仍绿）。
- **P2-4** `isWxidShaped` 与预览页 `MomentsExportPreviewPage.ACCOUNT_ID`（`:132`）是同一判据的**两份实现**
  （一个返回 null、一个回落目录名自身），已开始漂移（`(wxid_a)` 前导括号：tidy 跳过、预览认作 wxid_a）。
  建议预览侧委托 `MomentsLogic.wxidFromDirName(name) ?: name`。
- **P2-5** `legacyTxts` 每轮重建（5–6MB/轮）+ 清洗预算**不区分干净/脏**：洗完之后每轮仍白读 2000 个文件的全文
  （Android 上 `stat+readText` 约 0.5–2ms/个 ⇒ **每轮 1–4 秒**的固定 IO，注释里「几十毫秒」偏乐观）。
  便宜的做法：预算只对「本轮确实含 `://` 的文件」计数（或把已确认干净的文件名记进一个进程内 `HashSet` 跳过）。
- **P2-6** `n == 0` 时仍无日志；「扫盘失败」与「盘上没 txt」不可分（`scanExportedIds` 内部吞掉 `listFiles` 异常）。
  1 行：`legacyTxts` 为空时也打一条 `txt clean skipped total=0`。
- **P2-7**（遗留，上一轮已记）`cleanLegacyTxt:1019` 的 Windows fallback 先删后 rename，最坏丢 1 个 txt（Android
  上走不到）；`.clean` 残留无回收。

---

## 结论

A / B / P2-3 三项按上一轮方案改对了，且没有再引入算术错误：`start` 严格轮转、`n<预算` 不重扫、`round=0`
只在首轮、除零已挡。C 对真机样本的判定（URL 正则止于 `(`、`"l` 结构残留成对清掉、外链不动）经逐字节核对成立；
D 的三大风险里，「认错人搬错文件」与「`nick=null` 把 `昵称(wxid)` 改名成 `wxid`」**均不成立**（精确尾部比对 +
改名只由 `remark` 触发），目录顺序（clean→tidy）是硬约束且当前正确。

可以 GO。但 `tidyAccountDirs` 是本轮唯一**直接改写用户磁盘目录名**的代码，且它作用在「不在导出名单」的目录上
（没有主循环的 `nick` 兜底），所以 P1-1（`create=false`）与 P1-2（`nick==null` 跳过）这 2 行请务必同轮带上 ——
前者是 R99 P0-1 同型的空壳风险，后者会让「整理名字」的功能在反例下把名字变得更差且不可逆。
