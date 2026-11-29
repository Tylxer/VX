# R99 复验结论

## 判定：**GO**

上一轮唯一阻断项 P0-1 已彻底修掉（`create=false` 全路径零 `mkdirs`、零落盘），P1-1/P1-2/P1-3 的实现都改在了点上，
主循环行为无回归。剩余问题全部是「用例强度 / 可观测性」，不涉及正确性，可随下批补，不阻断本轮。

（静态核对，未跑构建；采信主会话已跑的 1317 例 0 失败与两处真变异结果。）

---

## 逐条

### 1. P0-1 `accountDir` 的 mkdirs 副作用 —— **已修**

`MomentsLogic.kt:274` 签名已加 `create: Boolean = true`，四条可能落盘的路径逐一核对：

| 路径 | 行号 | create=false 时 | 结论 |
|---|---|---|---|
| wxid 空 / `UNKNOWN_USER` 提前返回 | `:277-281` | `if (create) runCatching { d.mkdirs() }` — 不建 | ✅ |
| 缓存命中 | `:283-287`、`:289-292` | 只有 `isDirectory` 命中才返回，无 mkdirs | ✅ |
| `owned.isEmpty()` 分支 | `:313-316` | 只 `return Resolved(File(root, want), true)`，`mkdirs` 已挪走 | ✅ |
| 尾部统一 mkdirs | `:295` | `if (create) runCatching { r.dir.mkdirs() }` | ✅ |

缓存写入门槛 `MomentsLogic.kt:299`：
`if ((create || r.dir.isDirectory) && r.mergeOk) accountDirCache[key] = r.dir.name`
—— `create=false` 且目录不存在 ⇒ 不写缓存，符合要求（不会出现「缓存了不存在的名字 ⇒ 每行全量 listFiles + remove」）。
`create=false` 且目录**已存在**（分裂目录归并场景）仍写缓存，正确：目录真的在，`isDirectory` 命中成立。

四处调用点：

- `MomentsExport.kt:817`（主循环）—— 不传，走默认 `true` ⇒ 与改前一致仍建目录；
- `MomentsExport.kt:1670`（`backfillImages`）—— `create = false` ✅
- `MomentsExport.kt:1777`（`backfillVideos`）—— `create = false` ✅
- `MomentsExport.kt:1940-1943`（`viddl` 探针，多行参数）—— `create = false` ✅

全仓库 `accountDir(` 只有这 4 处（`VoiceBackup.kt` 的 `accountDir()` 是另一个私有函数，无关）。三处回填/探针后面紧跟
`if (!File(dir, textFileName).exists()) { noTxt++; continue }`（`:1674`、`:1781`），不会再落盘 ⇒ 空壳目录问题消失。

### 2. P1-1 `bodyForExport` / `looksLikeMediaUrl` —— **已修**

`MomentsLogic.kt:1214-1227`：
- `if (!URL_RE.matches(s)) return false` —— **整串**匹配 `URL_RE`（`:488` 的 `https?://[^\s\u0000-\u001f"'<>()\\]+`），
  `看http://shmmsns.qpic.cn/x` 首字符不是 `h` ⇒ 不匹配 ⇒ 不吃「看」。✔
- host 提取比建议稿更稳：`substringAfter("://") → substringBefore('/') → substringBefore('?') → substringAfter('@') → substringBefore(':') → lowercase`，
  顺带处理了 userinfo 与端口。✔
- 判定 `host == it || host.endsWith(".$it")` —— `notqpic.cn` 不命中、`qpic.cn.evil.com` 不命中；`shmmsns.qpic.cn` 命中。✔
- `bodyForExport:1236-1240` 只在 `looksLikeMediaUrl(text)` 为真时替换，其余原样。✔

用例 `bodyForExportKeepsTextGluedToLink:1069-1075` 同时锁住「贴字不吃」与 `notqpic.cn` 两条，与主会话的域名变异（⇒ 2 条红）一致。
`looksLikeUrlOnly` 保持原语义未动（预览侧 `MomentsExportPreviewPage.kt:355` 已改成委托），导出侧不吃字、预览侧仍显示链接，二者不再互相背刺。

### 3. P1-2 rename 失败仍写缓存 —— **已修**

- `mergeInto:386-392`：`failed++` + `logW("DIRMERGE rename fail …")`；
- `MergeStat(moved, skipped, removed, failed)`（`:353`）把 failed 带出；
- `resolveAccountDir:329-332`：`failed += st.failed`，`if (failed > 0) ok = false`；日志 `:334-337` 已含 `failed=$failed`；
- `accountDir:299` 用 `r.mergeOk` 参与判断 ⇒ 有 rename 失败就**不写缓存**，下一行会再试。

失败计数进日志（DIRMERGE 汇总行 + 逐文件 W 行）已具备，现场可判读。

### 4. P1-3 预建空日期目录 —— **已修**

`mergeInto:370-393`：`targetDir` 改成 `var targetDir: File? = null`，`mkdirs` 延迟到
`val t = targetDir ?: run { if (!dayTarget.isDirectory) runCatching { dayTarget.mkdirs() } … }`（`:381-385`），
即「确认有一个文件真的不在目标、要搬」之后才建。全部跳过时不会留下空日期目录。

⚠️ 一处措辞需要澄清（不是缺陷）：严格说「**全冲突** ⇒ 新建空日期目录」本来不可达 ——
冲突判据是 `File(dayTarget, f.name).exists()`（`:377`），能冲突就说明 `dayTarget` 已经存在。
改动真正救的是「**空日期目录 / 只含子目录的日期目录**」（`f.isDirectory → continue`，`:376`）这类，
旧代码会为它凭空建一个 0 条的目标日期目录。行为正确，只是覆盖该场景的用例还没有。

### 5. P2 `pickKeeper` 的 `lastModified` 分支 —— **补了，但用例偏弱（建议下批收紧）**

`MomentsLogicTest.kt:1116-1129` 构造了两个都不等于 `want` 的目录（`旧名A` mtime=now、`旧名B` mtime=now-10min），
断言选 `旧名A` 且把对方内容并进来。能抓住的变异：**`compareByDescending` → `compareBy`（升序）**，会选到 `旧名B`，必红。

但抓不住的变异：**`dirs.first()` / `sortedBy { it.name }.first()`** —— 因为「较新的」`旧名A` 恰好同时是
「先创建」且「名字 Unicode 更小」的那个，`listFiles()` 在 NTFS/ext4 上都极可能先返回它，改成忽略 mtime、纯按名字升序也照样绿。
修法（一行）：把较新的那个换成 `旧名B`（名字更大、后创建），则纯按名字/按返回顺序选都会红，才真正锁住「mtime 优先」。
附带：复核建议的「mtime 相同 ⇒ 按名字升序稳定」这条仍缺（`thenBy` 的兜底无覆盖）。

### 6. 回归 —— **与改前一致**

- `:817` 默认 `create=true` ⇒ `accountDir` 内 `:295` 仍 `mkdirs` 好友目录；随后 `:820` 的
  `if (!dir.exists() && !dir.mkdirs())` 建的是**日期目录**，层级未变。
- `usableSpace` 取 `:838` 的 `dir`（日期目录，已 mkdirs 之后）⇒ 不会因不存在返回 0 误判空间不足。
- `File(dir, textFileName(...))`（`:829`）、`tmp`（`:859`）、`copyImagesForRow(... dir)`（`:870`）、
  `copyVideosForRow(row, dir, ...)`（`:872`）全部仍指向日期目录，未上移/下移一层。
- 回填侧 `copyVideosForRow` 内部 `:1538 if (!dir.exists()) dir.mkdirs()` 不会被无 txt 的行触发（前面已 `continue`），
  且它作用于日期目录，与 P0-1 不冲突。
- `exportDir` 保留未删，生产路径已无引用（仅注释 `MomentsExport.kt:36`、`MomentsExportPreviewPage.kt:30` 提及），无双真值源。

---

## 新引入问题

无功能性新问题。三点观察（都不阻断，建议记入交付说明/下批）：

1. **回填每行一次 `root.listFiles()`**：`create=false` 且目录不存在时按规范不写缓存 ⇒ 该 wxid 的每一行都会在
   `DIR_LOCK` 内重扫根目录。`MAX_BACKFILL_PER_RUN = 200` ⇒ 每轮最多 200 次 `listFiles`，量级可控，
   但相对「改前纯字符串拼接、零 IO」是新增开销；只在开了 `copy_images`/`copy_videos` 时发生。
2. **rename 持续性失败的 wxid 永不进缓存**：`mergeOk=false` ⇒ 该 wxid 的每行都全量扫描 + 重试一次。
   这是 P1-2 的**预期代价**（本来就是要重试），但会放大第 1 点的开销；跨挂载点/权限问题下日志会出现每行一条 `rename fail`。
   `:397-398` 的「源目录没删净但不是 rename 失败」（例如残留 `notes/` 未知子目录）不计入 failed，符合「未知子目录原样留着」的约定，不算漏判。
3. **「不写缓存」这条不变量无测试**：`accountDirWithoutCreateDoesNotTouchDisk:1084-1093` 只断言了「根目录为空」，
   即使把 `:299` 的条件改回无条件写缓存，该用例仍绿（`isDirectory` 校验会掩掉）。属难观测项，接受，别把它当已覆盖。

另：`resolveAccountDir` 抛异常时 `:293-294` 的兜底 `Resolved(..., true)` 仍会写缓存 —— 与改前一致，且此时目录必然不存在/扫描失败，
下一行 `isDirectory` 会失效重扫，不构成新问题。
