# R99 复验（第二轮）：有备注时目录跟随备注改名

## 判定：**GO**

新增判据（有备注 ⇒ 目录名必须等于 `备注(wxid)`；没备注 ⇒ 一律不改名）实现方式正确，
7 条必查全部通过，无数据正确性问题。剩下的两条是「改名可能被进程内缓存挡住 / 失败不重试」，
属于**效果延迟**类（不丢数据、不建错目录、进程重启自愈），建议下批补，不阻断本轮。

（只读静态核对，未跑 gradle / adb；采信主会话全量 1317 例 0 失败 + 变异「`hasRemark` 恒 false ⇒ 用例红」。）

---

## 逐条

### 1. 改名时机（合并之后、用 keeper）—— ✅

`resolveAccountDir`（`MomentsLogic.kt:314-351`）顺序是：扫 `owned` → `pickKeeper` → `owned.size>1` 时逐个 `mergeInto(d, keeper)` → **最后**才 `renameToRemarkName(keeper, want, …)`（`:350`）。

- `mergeInto`（`:394-431`）里 `File(keeper, day.name)` 都是**瞬时**对象，用完即弃，函数返回后不再持有；
- 改名后 `keeper` 这个 `File` 确实指向旧路径（失效），但**没有任何后续代码再碰它**：
  `renameToRemarkName` 成功时返回 `target`（新路径，`:365`），`Resolved` 带的就是它；
- 刚搬进来的文件随父目录一起被 `renameTo` 搬走，不经过逐个文件重命名 ⇒ 不存在「搬到一半路径失效」。

结论：改名不会让刚搬进来的文件失去路径。✔

### 2. `want` 的计算与回退 —— ✅

`:317-318`：
```kotlin
val shown = safeName(remark).ifEmpty { displayName }
val want = userDir(shown, w)
```
`safeName`（`:126-134`）对空白串、纯非法字符、纯 `_`/`.`/空格 三种情况都返回 `""`（`:128`、`:132-133`），
因此 `ifEmpty` 一定退回 `displayName`；`userDir`（`:137-146`）再清洗一次并拼 `(wxid)`。
`remark="   "` → `""` → 用 displayName；`remark="///"` → `cleaned="___"` → 全下划线 ⇒ `""` → 用 displayName。✔

### 3. 没备注时绝不该改名 —— ✅

`hasRemark = safeName(remark).isNotEmpty()`（`:350`），与第 2 条的 `shown` 判据**同一个表达式**，
所以「有没有备注」与「该叫什么」永远一致（不会出现「want 退回昵称却仍执行改名」）。
`renameToRemarkName` 第一行 `if (!hasRemark || …) return keeper`（`:360`）直接短路。

- `remark=null` / `remark=""` / `remark="   "` ⇒ `safeName` = `""` ⇒ `hasRemark=false` ⇒ 不改名。✔
- 补齐：没备注时连 `want` 都不生效（只是选主时的偏好名），已有目录名前缀/昵称都不会被动过。

### 4. 改名与缓存 —— ✅

`:305` `accountDirCache[key] = r.dir.name`，而 `r.dir` 是 `renameToRemarkName` 的**返回值**
（改名成功 = `target`，失败/不该改 = `keeper`）⇒ 缓存里永远是**磁盘上真实存在**的那个名字，不会存成旧名。
缓存命中侧（`:289-293`、`:295-298`）仍走 `isDirectory` 校验，被外部删掉会重新扫描。✔（另见新问题 P2-1）

### 5. `create=false` 回填不会「反建」目录 —— ✅

- `renameToRemarkName` 只在 `owned` **非空**时才可能被调用（`:322-325` 的 `owned.isEmpty()` 提前返回在其之前）；
  `keeper` 一定是 `root.listFiles()` 里挑出来的**已存在目录** ⇒ 「只在目录已存在时才改名字」成立。
- `create=false` 的落盘口径未变：`:301` 仍是 `if (create) mkdirs`；`:305` 缓存门槛仍是
  `(create || r.dir.isDirectory)`。改名成功后 `target.isDirectory == true` ⇒ 会写缓存，正确（目录真的在）。
- 回填/探针拿到的是改名后的真实路径，紧接着的 `File(dir, textFileName).exists()` 判据（`MomentsExport.kt:1678`、`:1787`）照常工作。
- ⚠️ 一个措辞级差异（不阻断）：`create=false` 现在**也会 rename**（它属于「改写已有目录名」，不是「新建」）。
  与 KDoc「只定位、不落盘」不冲突（不落任何新内容），但建议在 KDoc 里补一句，免得后来人以为 create=false 是纯只读。

### 6. `nameOf` 的缓存语义 —— ✅（可接受）

`MomentsExport.kt:955-968`：`cache[w]` → `(显示名, 备注原文)`，只在至少一项非空时写入（`:966`）。
同进程内备注变了不会刷新 —— 导出一轮是秒级、进程内 friend_cache 由通讯录同步维护、且 `Kv` 也没有推送式失效通道，
短生命周期取舍成立。`nick` 语义未变（`remark ?: nickname`，`:965`），与改前 `nickOf` 等价。✔

### 7. 回归：`nick` 仍然「备注优先的显示名」—— ✅

改前 `nickOf` 返回 `remark.ifEmpty{nickname}`；改后 `nameOf().first = remark ?: nickname`，**逐字等价**。
三处解构（`:803`、`:1668`、`:1777`）之后：
- `listHitResolved(c, row.userName, nick)`（`:804`）不变；
- `MomentsLogic.Item(nick = nick)`（`:852`）→ `renderText` 的 `作者=` 段不变；
- 目录的 `displayName` 参数不变（`remark ?: nickname`）。

`viddl` 探针（`:1946-1948`）取 `nameOf(...).first`、不传 remark ⇒ `hasRemark=false` ⇒ 不会改名，
但它靠 `isAccountDirOf(wxid)` 从磁盘反查，仍能定位到**已被改成备注名**的目录。✔

---

## 新引入问题（按严重度）

### P2-1 缓存键不含 remark ⇒ 同进程内「先无备注解析过一次」就再也不改名
`accountDir:288-298` 命中缓存直接 return，不看 `remark`；缓存只有在目录被删时才失效，生产代码**从不**调
`clearAccountDirCache()`。两种现实触发路径：
1. `viddl` 探针（remark=null）先跑，之后同一进程再跑导出；
2. 首次导出轮时 `GroupDb.findFriend` 还是 null（通讯录同步未跑完）⇒ 以 remark=null 解析并写缓存
   （`create=true` 分支无条件写），之后同步完成、备注可用，但缓存命中，**整个进程生命周期都不改名**
   （Xposed 模块活在微信进程里，可能好几天）。
影响：仅「目录名没跟上备注」，不丢数据、不建错目录、无日志（静默）。修复很小：命中缓存时若
`remark` 清洗后非空且 `hit.name != userDir(safeName(remark), w)` ⇒ 删缓存重扫；或把 `hasRemark` 并进 key。

### P2-2 改名失败仍写缓存，与「下次再试」的注释不符
`:305` 只用 `r.mergeOk`（只反映 `mergeInto` 的文件 rename 失败），**不含** `renameToRemarkName` 的失败；
`:367` 注释写「下次再试」，实际由于缓存命中的是旧名，重试窗口变成「下一个进程」。
同样是效果延迟、无数据风险。建议让 `Resolved` 多带一个 `renamed`/`renameOk`，失败时不写缓存（或写时带上重试计数）。

### P3-1 用例只覆盖 `remark = null`，`""` / `"   "` / `"///"` 三条「不该改名」判据无用例
`MomentsLogicTest.kt:1131-1137` 只断言了 `null`。第 2/3 条我已静态核对无误，但这三条恰是变异最容易漏的
（例如把 `hasRemark` 写成 `remark != null`，三条里只会有 `""` 红）。建议各加一行断言，成本几行。

### P3-2 `viddl` 探针的选主口径与生产不一致
`:1947` 不传 remark ⇒ 探针的 `want = 昵称(wxid)`，而生产是 `备注(wxid)`。多目录时探针可能选到**不同的 keeper**
（生产会优先备注名目录）。因为 `mergeInto` 有「目标已存在一律跳过」保护，最坏只是多搬一次、不丢数据；
但探针输出的 `file=` 路径可能与生产轮次不一致，排查时不要拿它当唯一依据。

### P3-3 删除备注后目录保留旧备注名（不回退到昵称）
`hasRemark=false` ⇒ 完全不改名，于是「备注→删除备注」后目录仍叫 `旧备注(wxid)`。
与用户「不用新改的昵称」一致（不跟着变），我判定可接受；若产品上希望回退，需要另立判据（会与「不许跟昵称变」冲突），建议先找用户确认，不要顺手改。

### P3-4 异常兜底路径忽略 remark
`:300` `getOrElse { Resolved(File(root, userDir(displayName, w)), true) }` —— resolve 抛异常时会退回
`昵称(wxid)`，若此刻已存在 `备注(wxid)` ⇒ 可能又分裂一个目录。`resolveAccountDir` 内部已全程 `runCatching`，
触发概率极低，记一笔即可。

---

## 结论

**GO**：判据 1-7 均成立，`11🐰 / 菟纸姐姐` 真机样本路径已由
`accountDirRenamesToRemarkButNotToNickname`（`:1117-1138`）锁住（合并 + 改成备注名 + 旧目录消失 + 无备注不改名）。
P2-1/P2-2 建议随下批修（都只是「改名可能被缓存拖到下次进程」），P3 全部为用例强度与措辞。
