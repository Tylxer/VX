# R99 复核结论

## 判定：**NO-GO**（1 处必须修，1 处建议同批修；其余为可选加固）

阻断项只有一条，但它是**生产路径上的确定性回归**，且正好命中反馈用户自己的配置（开了图/视频导出）：

> `accountDir` 现在带 `mkdirs()` 副作用，被接进了 `backfillImages` / `backfillVideos` / `viddl` 探针 ——
> 这三处原来只**拼字符串**、不落盘，现在会给「还没导出过任何 txt 的好友」建空目录。
> 计入导出名单之外的好友 ⇒ 根目录被上千个空文件夹堆满（详见 P0-1）。

除这一条外，**没有发现任何丢文件的路径**，P0-2/3/4/5 全部通过（结论见各节）。

---

## P0

### P0-1（阻断）`accountDir` 的 mkdirs 副作用导致根目录被空目录灌满

- 位置：`MomentsLogic.kt:291`（`runCatching { dir.mkdirs() }`）、`MomentsLogic.kt:303-307`（`owned.isEmpty()` 时 `d.mkdirs()`）
  被以下三处调用：
  - `MomentsExport.kt:1667-1670`（`backfillImages`，每轮最多 `MAX_BACKFILL_PER_RUN = 200` 条）
  - `MomentsExport.kt:1772-1775`（`backfillVideos`，同上）
  - `MomentsExport.kt:1935-1940`（`viddl` 探针）
- 现象：改动前这 3 处是 `File(MomentsLogic.exportDir(...))` —— 纯字符串拼接，**零 IO**，随后
  `if (!File(dir, textFileName).exists()) { noTxt++; continue }` 对不存在的目录直接跳过。
  改成 `accountDir(...)` 后，**每个扫描到的 row 都会先把 `<root>/昵称(wxid)/` 建出来**，然后才判断 txt 在不在。
  于是：
  1. `backfillImages`/`backfillVideos` **不走 `listHitResolved`**（它们只能靠「txt 不存在」间接过滤），
     ⇒ 名单外用好友、从没导出过的好友、被广告/去重跳过的好友，统统被建一个**空目录**；
  2. 游标会轮转（`fillCursor`），200 条/轮 × 若干轮 ⇒ 最终 sns 库里出现过的**所有好友**都会有一个空文件夹；
  3. 用户看到的正是「同一好友两个文件夹」的反面现象：一堆 `张(wxid_a)`、`李(wxid_b)` 空壳，
     再叠加本轮要解决的改名分裂，现场更难判断；`scanExportedIds` 的遍历规模也白白变大。
  4. `copy_images` / `copy_videos` 默认 false，但**本 bug 的反馈用户恰恰开着**（他在收 img_*/vid_*），所以必现。
- 判据：这不是理论推演 —— `resolveAccountDir` 在 `owned.isEmpty()` 分支无条件 `d.mkdirs()`，
  而 backfill 的调用发生在 `textFileName(...).exists()` **之前**。
- 改法（最小改动，保持零 Android 依赖）：
  ```kotlin
  fun accountDir(root: File, displayName: String?, wxid: String?, create: Boolean = true): File
  ```
  - `create == false` 时：`owned.isEmpty()` ⇒ 直接 `return File(root, want)`（**不 mkdirs**）；
    `owned.isNotEmpty()` ⇒ 照旧选主 + 合并（合并只动已有目录，不会造新壳）。
  - `accountDir` 尾部 `runCatching { dir.mkdirs() }` 也要受 `create` 约束；`create=false` 时**不要写缓存**
    （否则缓存里存了个不存在的名字，命中校验 `isDirectory` 每次都失败 ⇒ 每行都全量 `listFiles()`，
    200 行 × 上千目录 = 明显卡顿）。
  - 3 个调用点改成 `accountDir(..., create = false)`；主循环 `MomentsExport.kt:816` 保持默认 `true`。
  - 更干净的做法是另开 `findAccountDir(...) : File?`（无目录返回 null，backfill 直接 `noTxt++`），
    避免 `create` 布尔参数被后续调用方误用。
- 补测：`accountDir(root,"张三","wxid_a", create=false)` 之后 `assertFalse(File(root,"张三(wxid_a)").exists())`；
  且第二次调用（清缓存）仍不建 —— 这条用例现在缺失（见 P2-3）。

### P0-2 合并过程会不会丢文件 —— **不会**（结论：PASS）

逐条走查 `mergeInto`（`MomentsLogic.kt:341-372`）：

- 唯一的删除动作有两处，都是「先确认空、再删」：
  - `:367` `if (day.listFiles().isNullOrEmpty()) day.delete()`
  - `:369-370` `if (empty) src.delete()`
- 即使 `listFiles()` 因 IO 错误返回 **null** 被 `isNullOrEmpty()` 判成「空」，`File.delete()` 对
  **非空目录**在 Linux/Android 与 Windows 上都返回 false、不做事 ⇒ 不会连带删掉文件。
- 没有「先删目录后搬」的顺序问题；`renameTo` 失败只 `logW`（`:359-364`），文件与目录都不动。
- 进程被杀（中断）：`renameTo` 在同分区是原子的，最坏结果是「源目录半空 + 未删」；
  下次（新进程）`owned` 仍认得出源目录，继续搬完 —— 幂等。
- **没有**任何路径出现「文件既不在源也不在目标」。
- 副产物（非丢数据）：目标目录 `mkdirs` 失败被 `runCatching` 吞掉（`:349`），随后 `renameTo` 失败只留日志，
  不会误删 ⇒ 只是搬不动。**唯一的后果是长期残留两套目录**，见 P1-4。
- 另一处附带副作用：`:348-349` 在「还不知道有没有文件要搬」时就 `target.mkdirs()`，
  冲突全跳过时会**给主目录造一个空日期目录**（用户会在预览页看到一个 0 条的日期文件夹）。
  建议把 `mkdirs` 挪到「第一个真的要搬的文件之前」，或搬完发现 `target` 是本函数新建且为空则删掉。

### P0-3 `renameTo` 的平台语义 —— **没有路径把「目标已存在」交给 renameTo**（PASS）

- `mergeInto:355` 先 `if (to.exists()) { skipped++; continue }` 再 `:359 renameTo`，唯一入口。
- Linux 会覆盖、Windows 返回 false 的差异被这层前置检查挡住；`to` 的父目录必在（`:349` 先 mkdirs）。
- 其它 `renameTo`：`MomentsExport.kt:862` `tmp.renameTo(txt)` —— 目标 txt 在 `:831` 与 `:799` 已去重确认不存在，
  与本轮改动无关。
- 并发：同进程内导出/回填/探针共用 `running` 单航班，`accountDir` 另有 `DIR_LOCK`；
  `copyImagesForRow` 与 merge 落到同一日期目录的理论窗口，文件名按 `snsId` 唯一，且并发被单航班排除。

### P0-4 选主确定性 —— **确定**（PASS），但 `lastModified` 分支无测试

- `pickKeeper:331-333`：`compareByDescending { lastModified() }.thenBy { it.name }`。
  `thenBy` 名字升序**是全序的兜底**（同 wxid 的两目录名必然不同），所以 `lastModified` 相同也不会「这次 A、下次 B」。
- 更要紧的是：合并后 keeper 会被写入（mtime 变新），即使 `want` 不存在，下一轮也稳定落在同一目录；
  唯一可能抖的是「合并有冲突、源目录残留」的场景，此时两个目录的 mtime 会互相超越，
  但**每轮都搬不动任何文件**（都冲突/都已在），不会再搬第二次 ⇒ 无来回搬运。代价只是日志每轮一条。
- 注意：`lastModified` 分支**目前没有任何用例覆盖**（见 P2-1）。

### P0-5 缓存与真实目录一致性 —— **不会返回不存在/错误的目录**（PASS）

- 键 `root.path + '\0' + w`：换根后 key 变；**改回原根**时 key 一致、`hit.isDirectory` 命中且目录确实还在 ⇒ 正确。
- 手改名 / 清理工具删目录：`isDirectory` 为 false ⇒ `remove` + 重扫（`:279-283`、`:285-288`）。
- 值只存 `dir.name`（相对名），`File(root, name)` 每次重建，没有「缓存了别的 root 的 File」问题。
- `File("a/b/")` 的 `path` 会规范化掉尾斜杠，`File(root)` 与 `File(c.root)` 同键，OK。
- 遗留点（非阻断）：`clearAccountDirCache()` 在生产代码里**没有任何调用点**（只有单测）。
  目前靠 `isDirectory` 校验兜住了「目录被删/被改名」，所以不构成 bug；
  但「合并失败后想重试」也拿不到这个入口（见 P1-4）。

### P0-6 4 处调用点接线 —— **正确**（PASS）

- `:816-819` / `:1667-1670` / `:1772-1775` / `:1935-1940` 全部是
  `File(accountDir(File(root), nick, row.userName), dayDir(millisOf(createTime)))`；
  `dayDir` 不传 zone ⇒ 等价于旧 `exportDir` 的默认 `systemDefault`；`userDir` 语义与旧版一致（nick 为 null 时落到裸 wxid）。
- 日期目录 `mkdirs` 仍在：`MomentsExport.kt:820`；`usableSpace` 拿的仍是日期目录 `:838`（mkdirs 之后，`File.usableSpace` 不会因为不存在返回 0）。
- 探针 `:1936` 的副作用就是 P0-1 的第 3 条（会建空目录），严重度低于 backfill，随 P0-1 一起修即可。
- `grep` 确认全仓库没有第二处自己拼 `userDir(...)`/`join(...)` 拼账户目录的地方，不存在漏改的调用点。

---

## P1

### P1-1 `bodyForExport` 判据：`looksLikeUrlOnly` 只看「无空格」，正文贴着 CDN 链接时会被吃掉

- 位置：`MomentsLogic.kt:1171-1172`（`looksLikeUrlOnly`）、`:1186-1187`（`looksLikeMediaUrl`）
- 现象：`"看http://shmmsns.qpic.cn/x"`（人与链接**之间没有空格**，中文里很自然）满足
  「含 `://` + 无空格 + 无换行」，再命中 `qpic.cn` ⇒ 真实文字「看」被替换成 `(无文字)`。
  同理 `"原图http://wxapp.tc.qq.com/…"`。
- 另有一处更宽的：`MEDIA_HOST_HINTS.any { body.contains(it) }` 是**子串**判定，
  `https://evil.com/?u=qpic.cn` 也算媒体地址（虽然它仍满足「整段是链接」，属误判而非丢字）。
- 现实概率低（真机上正文与 CDN 链接在 protobuf 里是不同字段、被非可打印字节隔开，
  `extractText` 会优先选非 URL 的那段），但修它只要一行，且是「静默吃掉用户文字」这类错误，值得同批修。
- 改法（判据变成「整段**恰好**是一个 http(s) URL，且 host 就是微信 CDN」）：
  ```kotlin
  private fun hostOf(u: String) = u.substringAfter("://", "").substringBefore('/').substringBefore('?').lowercase()
  fun looksLikeMediaUrl(body: String): Boolean {
      if (!URL_RE.matches(body)) return false          // 整串必须是一个 URL（URL_RE 已在 :460）
      val host = hostOf(body)
      return MEDIA_HOST_HINTS.any { host == it || host.endsWith(".$it") }
  }
  ```
  这样 `looksLikeUrlOnly` 可以原样保留（预览侧还要用它决定摘要显不显示链接），
  ⑧/⑧b/⑧c/⑧d 四条用例全部仍绿。

### P1-2 媒体段确实保留了（确认无连带删除）

`renderText:1224-1228` 的 `---- 媒体 ----` + `extractUrls` 循环未被改动，`bodyForExport` 只作用于正文段；
用例 `renderTextReplacesUrlOnlyBodyWhenMediaExists` 显式断言 `---- 媒体 ----` 还在。
→ 符合「正文不写 CDN 链接、媒体清单保留给下载用」。

### P1-3 冲突导致「两个文件夹依旧存在」是**有意的**，但需要可观测

同名文件（同一 snsId 的 txt / 同名 img）两边内容不同时，`to.exists() ⇒ skip`，源目录不空 ⇒ 不删。
这正确（覆盖就是丢数据），但也意味着**用户原始的抱怨在这一类目录上不会被修复**。
`DIRMERGE … skipped=N` 已经带出来了，建议：`skipped > 0` 时补一条 `logW`（含 keeper 名与 skipped 数），
并在交付说明里写明「冲突目录会保留，属于预期」。不要为此加「比大小/比 hash 再决定覆盖」——
风险高于收益。

### P1-4 `renameTo` 失败后，本进程内不会重试

`accountDirCache[key] = dir.name`（`:292`）在合并之后无条件写入。
若 `mergeInto` 有 rename 失败（跨挂载点/权限/SAF），本进程后续几千条 row 都命中缓存直接返回 keeper，
**源目录一整个进程生命周期内不再重试**（要等微信进程重启）。
- 改法：`mergeInto` 增加 `failed` 计数（现为 `Triple`，可换 `data class` 或第四元），
  `failed > 0` 时 `accountDirCache.remove(key)`（或不写缓存）—— 让下一轮 row 再试一次；
  配合 P1-3 的告警日志，现场可判读。
- 同类：`src` 未删净（`removed == false` 且 `skipped == 0` 说明是 rename 失败）也应视为失败。

### P1-5 名字一旦冻结就永不再改（设计后果，需确认可接受）

首次导出时 `nickOf` 取不到昵称 ⇒ 目录 `wxid_xxx`（裸 wxid）；之后好友缓存有了昵称，
因为「按 wxid 锚定、不改名」，这个目录就**永远是裸 wxid**，用户看到的是 `未知昵称(wxid_xxx)`。
这与本轮判据 1（不跟着改）一致，但请确认产品上接受；若要改，必须走「一次性改名 + 目录内容一起 rename」，
不建议本轮加。

---

## P2（单测质量：哪些判据没被锁住）

已确认有效的：`to.exists()` 跳过（变异成 `to.delete()+rename` ⇒ `accountDirNeverOverwritesOnConflict` 红）、
`endsWith("($w)")`（变异成 `contains(w)` ⇒ `accountDirHandlesNickContainingParens` 红）、
`MEDIA_HOST_HINTS`（去掉域名 ⇒ ⑧d 红）、`day.delete()`（去掉 ⇒ ② 的「源目录消失」红）、
`isAccountDirOf` 的 `name == w`（去掉 ⇒ ④ 红）。

**没锁住 / 等价变异（改错实现仍然绿）**：

1. `pickKeeper` 的 **`lastModified` 分支完全没测**：所有双目录用例的 `want` 都存在（走提前返回）。
   把 `sortedWith(compareByDescending{lastModified}.thenBy{name})` 换成 `dirs.first()`
   或把 `thenBy` 改成 `thenByDescending` **都不会红**。
   → 建议补一例：两个目录都不等于 `want`，mtime 一老一新，断言选新的；
   再加一例 mtime 相同（`setLastModified` 设成同值），断言按名字升序稳定（跑两次结果一致）。
2. **缓存的失效路径没测**：删掉 `:282` 的 `remove` 或 `:281` 的 `isDirectory` 校验，全绿。
   → 补一例：`accountDir` 拿到 A → `File(root, A).deleteRecursively()` +
     `File(root,"新名(wxid_a)/day/1.txt").mkdirs` → 再调，断言返回 `新名(wxid_a)`。
3. **`DAY_NAME_RE` 守卫没测**（`mergeInto:344-346`）：改成 `filter { it.isDirectory }` 全绿。
   真机风险是把用户手放在好友目录下的其它子目录一起搬走。
   → 补一例：源目录下放 `notes/图片.jpg`（非日期名），合并后断言 `notes/` 原样留在源目录。
4. **`f.isDirectory` 跳过没测**（`:353`）：日期目录里放一个子目录，删掉这行也不会红（renameTo 会把整个子目录搬走，
   反而"更彻底"）。至少喂一个 `2026-06-10-0516/sub/x.jpg` 断言不被动。
5. **`w == UNKNOWN_USER` 分支是等价变异**：`accountDirWithBlankWxidDoesNotMerge` 末尾那条
   `assertEquals(UNKNOWN_USER, unknown.name)` 在「把 UNKNOWN_USER 当普通 wxid 处理」时**结果相同**（都会返回 `unknown`）。
   真正的差别在「根目录里已有 `unknown/` 且还有别的目录时会不会被认领合并」，现有用例没构造这个。
   → 要么补「预置 `unknown/` + `unknown(另一个)`」的目录并断言不合并，要么承认该分支只靠 `isEmpty` 兜底。
6. **renameTo 失败路径（`:361-364`）零覆盖**（JVM 上难造），这是「不丢文件」的关键分支，
   建议至少在注释里明确「靠人工/真机验证」，而不是用绿测冒充覆盖。
7. `accountDirSecondCallMovesNothing` 里的 `skipped=1` 断言很脆（绑定日志文案）——
   好处是能锁住"第二次真的没搬"，坏处是改文案就红。可接受，但建议把断言拆成
   「`moved=0`」+「源文件内容未变」两条语义断言，减少文案耦合。

单测补充优先序：**1（选主）> 2（缓存失效）> 3（日期目录守卫）> 5（UNKNOWN）**。

---

## 已确认正确的点（复核通过，勿再改）

1. `isAccountDirOf` 用**精确尾部** `name == w || name.endsWith("($w)")`：`老王(wxid_a2)`、
   `张(三)(wxid_a)`、裸 `wxid_a` 三种形态判定都正确；`safeName(wxid, 64)` 与 `userDir` 内部同源，不会因清洗差异失配。
2. `accountDir` 的 `UNKNOWN_USER` / 空 wxid 分支：`userDir(displayName, null)` ⇒ 未知用户不会互相合并。
3. 合并不触碰**日期目录以外的子目录**，也不递归；只搬文件、遇同名跳过。
4. `resolveAccountDir` 只在 `DIR_LOCK` 内跑，且 `accountDir` 做了双重检查（锁外/锁内），
   `ConcurrentHashMap` + 只存名字的设计没有共享可变 `File` 的问题。
5. 主循环去重仍靠 `scanExportedIds(rootDir)`（`:757`，**递归整棵树**，合并前后都能扫到旧目录里的 txt），
   合并发生在扫描之后 ⇒ 不会把"已导出"误判成"未导出"而重写、也不会漏扫描导致重复下载图片。
6. `exportDir` 保留未删（单测与文档仍引用），没有留下"两个真值来源"的隐患 —— 生产路径已全部切到 `accountDir`。
7. 预览侧（`MomentsExportPreviewPage.kt`）：
   - `accountKeyOf:147-157` 取**最后一对**括号且要求内容匹配 `ACCOUNT_ID`（ASCII `[A-Za-z0-9_-]{3,64}`）
     ⇒ `李(三)` 的键是 `李(三)` 本身，不会和 `某人(wxid_a)` 串键；`张(三)`、`手写目录`、`unknown` 各自为键（已有用例）。
   - `groupByUser:226-249` 按 `accountKey` 分组 ⇒ 同一 wxid 的两个目录合成一行，条数相加（`renamedDirsMergeIntoOneMemberGroup` 已覆盖）。
   - `bodyOf:388-397` 把 `NO_BODY_TEXT` 精确等值地当空（`(无文字) 后面还有字` 仍保留），`bodyOfTreatsExportPlaceholderAsEmpty` 已覆盖；
     `summaryOf:341` / `lineSummary:373` 对「有媒体 + 纯链接」也不再摊 CDN，与导出侧一致。
8. `renderText` 只是把 `extractText` 换成 `bodyForExport`（`:1221`），`snsId/作者/时间/类型` 头与媒体段一字未改，
   `text.isEmpty()` 的「正文未能解析」兜底分支仍可达（`bodyForExport` 对空 content 返回 `""`）。

---

## 建议的落地顺序

1. 修 **P0-1**（`create` 参数或 `findAccountDir`）+ 补 P2-3 的对应用例 —— 这是唯一的阻断项；
2. 同批修 **P1-1**（URL 整串锚定 + host 精确后缀），一行改动、风险极低；
3. **P1-4**（rename 失败不写缓存）+ **P0-2 附带**（空日期目录不预建）；
4. 单测按 P2 的 1 → 2 → 3 → 5 补四条；
5. **P1-3 / P1-5** 不改代码，写进交付说明（冲突目录会保留、名字冻结是设计）。
