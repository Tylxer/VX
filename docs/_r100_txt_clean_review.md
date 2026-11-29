# R100 复核结论

**判定：NO-GO**（1 个阻塞项：历史 txt 清洗在正常路径上**根本不会执行**）

复核范围：只审本轮 3 处改动（`renderText` 去媒体段 + `stripLinksInExportedText` + `cleanLegacyTxt` + 4 例单测）。
R99 的目录锚定 / 备注改名已复核 GO，未重审。全程静态阅读，未跑 gradle / adb，未改源码。

---

## P0-1（阻塞）清洗调用点位于「去重跳过」之后 ⇒ 目标文件一条都洗不到

`MomentsExport.kt:801-804`

```kotlin
if (!cur.first(row.snsId, exported)) {   // 磁盘上已导出过 → 直接跳过
    sk++
    continue                              // ← 永远到不了下面的 txt.exists()
}
```

`SnsScanCursor.first`（`:152-153`）= `snsId !in exported && seen.add(snsId)`。
`exported` 来自 `scanExportedIds(rootDir)`（`:757`），而它扫的就是 `<snsId>.txt`（`parseExportedId` 能吃负号、能吃 `12345.txt`）。

⇒ **只要 txt 在盘上且名字可解析，它的 snsId 就一定在 `exported` 里 ⇒ 循环在 `:801` 就 continue，`:833` 的 `txt.exists()` 分支进不去，`cleanLegacyTxt` 一次都不会被调用。**

能真正走到 `:833` 的只有三种边角：
1. 已导出条数 > `SCAN_MAX_IDS = 20_000`（`:218`），扫描被截断，那些 id 不在集合里；
2. 某个子目录 `listFiles()` 抛异常，`scanExportedIds` `continue` 掉了（`:959`）；
3. 扫描与循环之间新落盘的文件（同一轮内不会发生）。

普通用户（几千条导出）⇒ 命中率 **0/几千**。用户要的「历史 txt 也清掉」等于没做。
连带后果：`:763` 那句注释「为 0 说明盘上已干净」和 `cleaned=0` 的自解释**都是错的**（0 的真实含义是「一次都没检查」），现场会据此误判。

**改法（推荐：独立一轮，别塞进热循环）**

清洗不需要 row 的任何字段，只在跳过热路径时执行天然收不到货。复用已有的那趟 walk：

```kotlin
// scanExportedIds 顺手把 File 也收下来
val txts = scanExportedTxts(rootDir)          // List<File>，同一趟 listFiles，零额外 IO
...
if (!stop) {                                  // 空间 abort 时不动盘
    var budget = CLEAN_TXT_PER_RUN            // 例如 200/轮，避免一轮洗两万文件
    for (f in txts) {
        if (budget-- <= 0) break
        if (cleanLegacyTxt(f)) cleaned++
    }
}
```

放的位置与 `backfillImages`（`:897`）/ `backfillVideos`（`:902`）同级即可，语义一致（"已导出条目的补做"）。
不建议把 `nameOf`/`accountDir`/`dir` 提到 `:801` 之前来喂这条分支——那会给每条被跳过的行加一次 `findFriend`（几千次 DB 查），代价远高于收益。

**验收判据**：真机上首轮 `cleaned>0`（有历史旧文件时），第二轮 `cleaned=0` 且盘上文件 mtime 不再变化。

---

## P0-2（建议同轮改，2 行）`cleanLegacyTxt` 是原地截断写，不是 tmp+rename

`MomentsExport.kt:938`：`txt.writeText(slim)`
`File.writeText` = `FileOutputStream(truncate)` + 写。窗口期内进程被杀 / 抛 OOM / 被 force-stop ⇒ 文件变**空或半截**。

后果比普通写失败重：去重是**按文件名**（`scanExportedIds`），坏文件下次仍在 `exported` 里 ⇒ 永远不会重新生成，用户看到的是一张永久性空 txt（内容虽还在 `sns_archive.content` 里，但没有自动修复路径）。
概率低（文件 ~300B），但同文件里新写路径（`:864-867` `tmp.writeText` + `renameTo`）已经是安全写法，这里不一致纯属疏漏。

**改法**：

```kotlin
val tmp = File(txt.parentFile, txt.name + ".tmp")
tmp.writeText(slim)
if (!tmp.renameTo(txt)) { tmp.delete(); return@runCatching false }
true
```

顺带：`renameTo` 失败要删 tmp，否则残留 `.tmp` 会被 `parseExportedId` 忽略（`TEXT_EXT` 不匹配）但会在目录里堆垃圾。

---

## P1

### P1-1 `---- 媒体 ----` 的截断是无条件的，且发生在正文判定之前 → 手改文件会掉正文尾巴
`MomentsLogic.kt:1309-1310`

```kotlin
val media = s.indexOf(MEDIA_MARK_LEGACY)
if (media >= 0) s = s.substring(0, media).trimEnd() + "\n"   // 无条件，且连 mark 都没判
val mark = s.indexOf(BODY_MARK)
if (mark < 0) return s                                        // 已截断，照样返回
```

只剩 `contains("://")`（在外层 `:935`）这一道闸。反例：用户在自己补写的纯文本里写了 `---- 媒体 ----`，后面还有个链接 ⇒ 后面内容整段消失，且 `:1312` 的「没有正文标记就一个字都不改」被绕过。
（我们自己的 writer 从不把该串写进正文，所以真机概率极低，但这是不可逆的用户数据。）

### P1-2 标记定位没有「行首」约束（问 2 的答复）
`MomentsLogic.kt:1311-1314`

- **正常情况安全**：`indexOf` 取**首次**出现，`---- 正文 ----` 是固定头第 5 行，一定早于正文里的同串 ⇒ 不会把正文里的同串当分隔。判据成立。
- **两个反例**（都需要用户手改/手塞文件）：(a) 纯文本文件（无头）自己写了 `---- 正文 ----` 且后面是 CDN 链接 ⇒ 会切；(b) 正文里写了 `---- 媒体 ----` ⇒ 命中 P1-1。
- **修法（一行，两个问题一起治）**：只认行首标记，并且要求有完整头：

```kotlin
fun markAt(s: String, m: String): Int {
    var i = s.indexOf(m)
    while (i >= 0 && i > 0 && s[i - 1] != '\n') i = s.indexOf(m, i + 1)
    return i
}
// 入口：if (!s.startsWith("snsId=")) return raw   // 不是我们写的文件，一个字不动
```

### P1-3 「两行：第一行 URL 第二行文字」不会被误吃（问 3 的答复：安全）
`MomentsLogic.kt:1267` 用的是 `URL_RE.matches(s)`（**整串**匹配），`URL_RE`（`:537`）字符类是 `[^\s…]`，`\s` 含 `\n`/`\r` ⇒ `"http://a/x\n今天真好"` 整串 **不匹配** ⇒ `looksLikeMediaUrl` false ⇒ 正文原样保留。
`looksLikeUrlOnly` 的 `contains('\n')` 在这条链路上根本没被用到（它只服务预览摘要，`:355`），所以「导出侧靠 contains、预览侧靠 matches」这两套判据同时挡住了该场景，结论是双保险，不冲突。
单行 CRLF 正文（`"url\r\n"`）经 `trim()` 变成 `"url"` ⇒ 仍会被替换，符合预期。

### P1-4 两道前置闸是否会漏掉「有媒体段没 URL」的脏文件（问 4 的答复：不会，但要写清口径）
- `txt.length() > 64KB` 跳过：旧格式媒体段最多 20 条 URL（`extractUrls` limit）≈ 3KB，永远到不了 64KB；只有用户手塞的大文件会被跳过——那本来就不该改。
- `!raw.contains("://")` 跳过：`renderText` 只在 `extractUrls` 非空时写媒体段，段内必有 `http(s)://` ⇒ 不存在「有段无 URL」的自产文件。
- 结论：两闸不会漏。但 `:927-929` 的注释写「只读几百字节」是**错的**——`readText()` 读的是全文（上限 64KB），前置闸只能省 CPU 不能省 IO。注释要改，否则下一个人会以为这是零成本。

### P1-5 每轮读盘量（问 5 的答复）
- 单轮行数上限 `MAX_ROWS_PER_RUN = 500`（`:212`），导出间隔 ≥ `EXPORT_MIN_INTERVAL_MS = 10 min`（`MomentsLogic.kt:68`）。
- **修 P0-1 之前**：这条分支进不去，开销为 0——也正因如此，性能不是当前问题。
- **修 P0-1 之后**（按建议放在独立一轮、每轮 ≤200 文件）：典型 200 × ~300B ≈ 60KB/轮；最坏 200 × 64KB = 12.8MB/轮（需用户塞满 64KB 文件，且 `contains("://")` 命不中时也照样全读）。
- 洗过一次之后**不是零成本**：`contains("://")` 必须读全文才能判。想真正做到「一次之后零成本」，加一个持久化版本位（`Kv` int `MOMENTS_TXT_CLEAN_VER`，值 = 100）：本轮洗完写 100，之后整段跳过；新 legacy 文件在 R100 之后不可能再产生（renderText 已不写媒体段）。这是比「按 mtime 抽查」更简单可靠的判法。
- 不建议按 `sk` 计数抽样：抽样会让"哪几条被洗"变成不确定行为，对账没法复现。

### P1-6 `cleaned` 计数（问 6 的答复：口径本身对，数值不可信）
`:836` 只在 `cleanLegacyTxt` 返回 true 时 `++`；`:940-943` 异常分支返回 false 并打日志，**不少算导出**、不污染 `w/er`，这部分正确。
问题是 P0-1 让它恒为 0，`cleaned=0` 不能当「盘已干净」的证据。修 P0-1 时**必须同时改 `:763` 的注释**，否则日志继续骗人。

### P1-7 幂等性（问 7 的答复：成立，无抖动）
逐形态核过 `stripLinksInExportedText`：
| 输入（R100 之后的新格式） | 结果 |
|---|---|
| 头 + `---- 正文 ----` + 文字 + `\n` | 无媒体段 → 不截；`body.trim()` 非空且非 CDN → `return s` 原样，**逐字节相同** |
| 头 + `---- 正文 ----` + `(无文字)` + `\n` | 同上，`(无文字)` 不是 URL → 不变 |
| 头 + `---- 正文 ----` + `(正文未能解析…)` | 不变 |
| 文字里夹链接（`看这个 http://…`） | `URL_RE.matches` 整串不匹配 → 不变 |

`trimEnd()` 只影响「媒体段被砍」那条路径，产出的 `…文字\n` 下一轮已无媒体段、`body.trim()` 仍非 URL ⇒ 收敛，不会第二轮再写。**抖动不成立。**

---

## P2（测试）

### P2-1 最有价值的缺口：域名白名单完全没有被覆盖（等价变异仍绿）
四处 strip/render 用例的 URL 全是 `http://shmmsns.qpic.cn/...`。把 `looksLikeMediaUrl` 的 `MEDIA_HOST_HINTS` 判定整段删掉（`return URL_RE.matches(s)`）或只留 `qpic.cn`，**4 例全绿**。
而代码注释（`:1256-1258`）明确说「用户自己写的外链不能被吃」——正是最该守的语义。缺的那一例：

```kotlin
@Test fun stripLinksKeepsUserExternalLinkInBody() {
    val raw = "snsId=9\n---- 正文 ----\nhttps://mp.weixin.qq.com/s/abc\n"
    assertEquals("公众号文章链接是用户内容，不许换占位", raw, MomentsLogic.stripLinksInExportedText(raw))
}
@Test fun stripLinksKeepsTcQqComMediaUrl() { /* 补 host 白名单另一支，防只留 qpic.cn */ }
```

### P2-2 `stripLinksLeavesPlainTextUntouched` 只覆盖「无正文标记」
问 8 的担心成立：它只证明 `mark < 0` 时原样返回。「**有正文标记但正文是文字**」这条只在 `stripLinksDropsLegacyMediaSection` 里被**部分**覆盖（只 `contains` 断言），若实现顺手改了头（比如重排行、丢 `时间=` 行），这三条仍全绿。
建议：把 `stripLinksDropsLegacyMediaSection` 的 contains/notContains 换成与期望串 `assertEquals`（期望 = 原 raw 去掉 `---- 媒体 ----…` 那两行），变异杀伤力立刻上来。

### P2-3 `body.isEmpty()` 是死条件（`:1315`）
`looksLikeMediaUrl("")` → `URL_RE.matches("")` = false ⇒ 前面那个 `body.isEmpty() ||` 永不改变结果。留着当意图注释可以，但别指望用例能守住它（守不住）。

### P2-4 建议补（不强求）
- 媒体段在文件**中间**（后面还有正文）——预期仍是整段截断（当前语义），钉住行为；
- 正文段为空（`---- 正文 ----\n\n`）；
- CRLF 行尾（Windows 手改过）：确认输出混用 `\n` 只是外观问题、且二轮幂等；
- `---- 媒体 ----` 出现两次；
- `---- 正文 ----` 出现在**正文里**（配合 P1-2 的修法，先红后绿）。

### P2-5 端到端缺口（P0-1 溜进来的原因）
`cleanLegacyTxt` 只被 `exportOnce` 调用，而 `exportOnce` 依赖真实 SnsInfo DB ⇒ 单测碰不到，「调用点是否可达」没人守。这也是本次唯一阻塞项能过全量 1322 例的原因。如果采纳「独立一轮清扫」，把这轮抽成 `cleanTxtRound(root: File, limit: Int): Int`（只吃 File，不碰 DB）就能纯 JVM 单测——放一个 legacy 文件进去，断言返回 1 且文件已洗；再放一个干净的，断言返回 0 且 mtime 不变。

---

## 已确认正确的点

1. `renderText`（`:1319-1346`）彻底不写媒体段；`BODY_MARK`/`MEDIA_MARK_LEGACY` 抽常量，与 `MomentsExportPreviewPage.kt:378` 的读者不冲突（预览侧仍能解析旧文件，`:389-392`）。全仓库 grep 无其他「媒体段」写方，也无下载链路依赖 txt（走 content BLOB），删段**不影响**图片/视频回填。
2. `stripLinksReplacesUrlOnlyLegacyBody` 的期望串推导正确：先砍媒体段 → 再判正文 URL → `head + "\n" + "(无文字)" + "\n"`，与 `renderText` 新格式逐字节一致（旧文件洗完 = 新文件形态，这点很关键，否则每轮都在两种形态间抖）。
3. `looksLikeMediaUrl` 的 host 判定（`:1266-1275`）是精确后缀：`notqpic.cn` / `qpic.cn.evil.com` 都不命中；`substringAfter('@')` 挡了 userinfo 伪装。逻辑本身没问题，缺的只是用例。
4. 整串 `URL_RE.matches` 而非 `find`，正确挡住了「看http://…」（无空格但有人写的字）。
5. `cleanLegacyTxt` 的异常处理不污染导出：失败只 `LogX.w` + 返回 false，`w/er/sk` 口径不受影响；64KB 上限与「只改自己的小文件」意图一致。
6. `cleaned` 已进结束日志（`:918`），位置与 `skipped/listMiss` 同级，对账格式一致。
7. 幂等性成立（见 P1-7），不会出现「每轮白写一次盘」。

---

## 结论

先修 P0-1（把清洗挪到「已导出条目也能到达」的位置，推荐独立清扫轮 + 每轮预算），P0-2 顺手改成 tmp+rename，P1-1/P1-2 用「行首标记 + `startsWith("snsId=")`」两行收掉；P2-1 那条外链用例建议随修一起补（它守的正是用户「别动我自己写的链接」这条最硬的语义）。
在此之前 `cleaned=0` 不代表盘已干净，不能作为交付证据。
