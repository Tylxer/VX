# 朋友圈「路径 → 已导出内容预览」装机前只读交叉复核

- 复核角色：`moments-preview-review-2`（只读子代理，Flash 档，§四⑥ 真机前交叉复核）
- 复核对象：`wxgroup/app/src/main/java/com/lx/wxgroup/feature/MomentsExportPreviewPage.kt`（新建 220 行）
  + `wxgroup/app/src/main/java/com/lx/wxgroup/ui/Rows.kt`（diff：`extraButton: Pair` → `extraButtons: List<Pair<String,(String)->Unit>>` + PATH 行加「预览已导出内容」）
  + `wxgroup/app/src/test/java/com/lx/wxgroup/feature/MomentsExportPreviewTest.kt`（新建 118 行 / 7 例）
- 只读声明：本轮**未**跑 gradle、未执行任何 adb 命令、未装机、未改任何开关/配置/源码；本文件是唯一写入产物。
- 实证来源：主会话定向 7/7 绿、全量 1272 例 0 失败、`assembleDebug` 成功（APK 3,387,776B）、真源码变异 1 例红后还原。复核侧只验「判据与代码是否自洽 + 单测是否真锁规格」，不重复跑构建。

## 复核点骨架

- V1 解析与导出结构对齐
- V2 只读性
- V3 UI 生命周期 / 线程
- V4 Rows.kt 接线回归
- V5 边界健壮性
- V6 单测与变异有效性
- V7 分包 / 档位 / 红线
- V8 反向判据

---

## V1 解析与导出结构对齐 —— **FAIL（1 项必修）**

结构逐项对齐（`MomentsLogic.kt` 为准）：

| 项 | 导出侧（真源） | 预览侧 | 结论 |
| --- | --- | --- | --- |
| 层级 | `exportDir` = `join(root, userDir(nick,wxid), dayDir(ms))`（:164-170），正好 2 层 | `scan` 只遍历 root→user→day 两层（:65-67） | 一致 |
| 日期目录 | `DAY_PATTERN = "yyyy-MM-dd-HHmm"`（:31） | 直接当字符串用，不解析 | 一致（且更能吃脏目录） |
| txt 名 | `textFileName` = `"$snsId.txt"`（:172） | `endsWith(TEXT_EXT)` + `parseExportedId` | 一致 |
| 半成品 txt | 先写 `<id>.txt.tmp` 再 `renameTo`（MomentsExport.kt:856-858） | `*.txt.tmp` 不以 `.txt` 结尾 ⇒ 自动排除 | 一致（draft 不会误入） |
| 图片名 | `imageFileName` = `img_${snsId}_${index}.$ext`（:317-320） | 前缀 `"img_${id}_"` + `.` 前片段必须纯数字 | 一致 |
| 负 snsId | 真机 `-3447438253133393222` | `parseExportedId` 显式吃 `-`（:184-187），长度上限 20 刚好装下 19 位数字+负号 | 一致（单测已覆盖） |
| 图片扩展名 | 导出固定传 `"jpg"`（MomentsExport.kt:1255） | 接受 `jpg/jpeg/png/gif/webp/bmp/heic` 超集 | 超集安全 |

串图守卫核查（这是本轮最关键的真机风险）：`img_12_0.jpg` 对 snsId=1 的 `startsWith("img_1_")` 在第 6 个字符处
（`_` vs `2`）即不匹配 ⇒ **能被挡住**；同时 `img_1_10.png` 仍能命中（`.substringBefore('.')` = `"10"`）。
主会话变异（去结尾下划线+数字校验）得 `expected 2 was 3`，方向正确。

**必修缺陷（P1）：`titleOf` / `summaryOf` 假设 txt 以正文开头，与真实导出格式不符。**
`renderText`（MomentsLogic.kt:960-988）写出的每个 txt 前 5 行都是固定头：

```
snsId=-3447438253133393222
作者=张三(wxid_a)
时间=2026-11-28 21:00
类型=.. 来源=.. localFlag=..
---- 正文 ----
<真正的正文>
```

`titleOf` 取 `text.lineSequence().first{非空}`（:94）⇒ 恒等于 `snsId=<id>`；
`summaryOf` 取前 60 字（:101-102）⇒ 恒等于 `snsId=… 作者=… 时间=… 类型=…`。
真机表现：列表每一行的主标题都是「昵称 · 日期 · snsId=-3447…」，副标题都是同一串内部字段，
**用户要看的正文在列表里完全不可见**；点进详情也从 `snsId=` 开始。
这与需求「点开能看到该目录下已导出的动态（… + 文本 + 图片缩略图）」直接冲突，且不是视觉小瑕疵 —— 是核心价值没达成。
根因在单测 fixture（见 V6）：7 例的 txt 全是手写纯文本，没有一例由 `renderText` 生成，所以这条缺陷在 7/7 绿里隐形。

低危小项（不阻塞，可一并修）：
- `img_1_.jpg`（序号为空）能通过 `all { it.isDigit() }`（空串恒真）⇒ 会当成 1 张图再解码失败占位。导出侧
  `imageFileName` 永远带非空 index，只有人工改名才可能触发，纯健壮性问题。
- 只按 `endsWith(".txt")` 判类型，`.TXT` 大写不认；导出侧恒小写，一致。

[DONE V1]

## V2 只读性 —— **PASS**

对新文件做写操作全量静态检索（`Kv.` / `delete*` / `mkdir*` / `writeText|writeBytes` / `createNewFile` /
`renameTo` / `sendBroadcast` / `startService|startActivity` / `.put`），**唯一命中是 :135 的 `Kv.getString`**。

逐条对表：

| 会不会动 | 实际调用 | 结论 |
| --- | --- | --- |
| 写 kv | 仅 `Kv.getString(Keys.MOMENTS_EXPORT_PATH)` | 不写 |
| 建/删/改文件 | 无 `mkdirs`／`delete`／`renameTo`／`write*` | 不动 |
| 改库 | 无 SQL、无 `GroupDb`、无 `SnsIndex` | 不动 |
| 发广播 | 无 `sendBroadcast`，不触发 `MomentsExport` | 不动 |
| 动开关 | 无 `Kv.put*`、不读改 `Prefs` | 不动 |
| 触发导出 | 无 `MomentsExport.run` 调用；扫的只是磁盘既有目录 | 不触发 |
| 图片 | `BitmapFactory.decodeFile`（只解码，不落缓存） | 只读 |
| 唯一写盘 | `LogX.i("MOMENTSPREVIEW detail …")`（:205） | 写的是模块环形日志，与业务数据无关 |

即：**即使整页点穿，也不会改变用户目录一个字节** —— 这条对「用户看不见 `Android/data`，只敢点开确认」的场景是硬前提，成立。

[DONE V2]

## V3 UI 生命周期 / 线程 —— **PASS（2 项观察项，不阻塞）**

1. **入栈/返回**：`Panel.push`（Panel.kt:73-85）走 `mainHandler.post` + `stack.add` + `render()`，`pop` 反向；
   预览页只实现 `title` / `build`，无自持 dialog、无 `closeInternal` 调用 ⇒ 返回键/「返回」按钮由 Panel 统一处理，
   回到朋友圈设置页时栈里上一页原样重绘（`render` 只 `removeAllViews` + 重 `build`），不会出现「返回到空白页」。
   入栈时 Panel dialog 必然在（从 PATH 行点的），走到 `stack.add` 分支而非 `openInternal`，不会把整个面板重置成首页。
2. **Context 归属**：`Panel.openInternal` 取 `HostContext.activity() ?: HostContext.app()`（:116）并作为 `ctx` 传给
   `build`，详情 `AlertDialog.Builder(ctx)`（:200）拿的是宿主 Activity —— 与 `BatchPicker.kt:115`、`MemberPage.kt:59`、
   `GroupManagerPage.kt:121` 的既有写法同构（6 处先例），不会 `BadTokenException`。
3. **两层 dialog**：详情弹窗在 Panel 弹窗之上再 `show()`，同 Activity 不同 window，安卓允许；且点击发生在 Panel 内行上，
   Panel 未被 dismiss ⇒ 关闭详情后仍停在预览页（符合直觉）。
4. **`decodeThumb` 防 OOM**：先 `inJustDecodeBounds=true` 拿 `outWidth/outHeight`（:210-212），`outWidth<=0` 直接 null（0 字节/坏图不进第二次解码），
   再 `while (w/sample > 480 || h/sample > 480) sample *= 2`（:213-214）折半 —— 折半只增不减、命中 480 边界即停，
   不会死循环（`sample` 溢出前必然已满足）。按 4000px 原图算 sample=8，解码后约 500px，单张 ≈1MB 内，
   详情逐张解码且不缓存 bitmap，列表里不预解码 ⇒ 不会出现「滚动时批量解码」型 OOM。解码失败用 `runCatching{}.getOrNull()`
   + 灰字占位（:181-185），单张坏图不会让弹窗崩。
5. **`UiKit.listView` 固定高度在栈页可用**：`listView(ctx, 0.48f)` 给的是屏幕高的绝对像素（UiKit.kt:123-133），
   正是为了避开「AlertDialog 内容区 WRAP_CONTENT + weight」的 0 高度坑；既有栈页同款用法 4 处
   （`GroupManagerPage` 0.40 / `MemberPage` 0.45 / `PickerPage` 0.42 / `BatchPicker` 0.50），可用性有先例。

观察项（真机各看一眼，不阻塞）：
- **主线程 IO**：`build`→`scan`（`listFiles` + 每条 txt 最多读 64KB）以及详情里的逐张 `decodeFile` 都在主线程。
  典型目录（几十~几百条、单 txt 1~3KB）在几十毫秒级；若用户导出过数千条，可能出现 100ms~1s 卡顿。目前无实测数据，
  不据此判 NO-GO，但装机后建议看一眼「点预览到列表出现」的迟滞。
- **嵌套滚动**：Panel body 是 `ScrollView`（`isFillViewport=false`，高 0.62 屏），页内固定高 ListView 占 0.48 屏，
  加上 3 条 note 后总高接近 0.62。ListView 自身可滑；只有当外层 ScrollView 也有可滚余量时才有抢手势的可能。
  先例（0.40~0.50）说明实践上没炸，仍建议真机试一次「列表里往下拖」。

[DONE V3]

## V4 Rows.kt 接线回归 —— **PASS**

- **签名收敛面**：`extraButton: Pair<String, () -> Unit>?` → `extraButtons: List<Pair<String, (String) -> Unit>> = emptyList()`。
  全仓检索 `extraButton` 只剩 PATH 一处实参（`Rows.kt:326`）+ 形参/局部（:368/:398/:426），**没有第二个调用点** ⇒
  NUMBER / TEXT / TIME 三类走默认 `emptyList()`，`extraButtons.map{}` 得空表、`forEachIndexed` 零次迭代 ⇒ 行为与改动前完全一致
  （无按钮、无额外监听）。默认值给 `emptyList()` 而不是 `null`，也避免了空安全分支。
- **SAF 按钮 lambda 语义**：`{ … }` → `{ _ -> … }`，参数未用，函数体逐字未改（仍调 `ExportDirSaf.launch` + `UiKit.toast` + `onOk(Kv.getString)`）
  ⇒ 等价。唯一差别是回调签名多了 `String`，编译期已闭合（`assembleDebug` 通过）。
- **「快照 → dismiss → 执行」顺序**：`val current = edit.text?.toString()?.trim().orEmpty()` 在 `dismiss()` **之前**取值
  （:421-424），比旧写法（dismiss 后由被调方自己取）更稳：dismiss 之后 `edit` 仍可读，但先取就不依赖「dismiss 后 View 未解绑」这一未写明的假设，无竞态、无空指针（`?.` + `orEmpty()` 兜底）。
- **索引对齐**：`extraBtns` 由 `extraButtons.map` 按序生成，点击时用 `extraButtons[i].second(current)` ⇒ 文案与动作不会错配
  （即使以后加到 3 个按钮也成立）。
- **窗口叠加**：预览走 `Panel.push`，内部 `mainHandler.post` ⇒ 必然在当前点击回调（含 `dismiss()`）返回后才 `stack.add + render`，
  不会出现「input dialog 还没消失就把 Panel 弹出来」的同帧争抢；且 input dialog 与 Panel 是两个独立 dialog，`push` 只是给
  已存在的 Panel 换页（`render`），不新建 window ⇒ 不存在「叠两层 Panel」。
- **输入为空**：`current` 为 `""` 时 `overridePath` 被 `takeIf{isNotBlank()}` 判掉，回落到 kv 里**已保存**的路径（:126-127）。
  即用户删空输入框点预览，看到的是上次保存的目录 —— 与按钮注释「看的就是自己填的路径」略有出入，属文案/交互小瑕疵，
  不构成读错数据（不会展示别人的目录），列建议项。
- 编译面：`extraButtons` 在 `apply{}` 内被 `dismiss()`（`AlertDialog` 成员）与闭包同时引用，作用域正确；`com.lx.wxgroup.ui.Panel.push`
  全限定名写法避免 import 冲突，无回归。

[DONE V4]

## V5 边界健壮性 —— **基本 PASS（1 项与 V1 同源的显示问题）**

| 场景 | 代码路径 | 真机表现 | 结论 |
| --- | --- | --- | --- |
| 目录不存在 / 路径为空 / 无权限 | `!root.isDirectory` → `exists=false`（:60） | 页内一行灰字「目录不存在或不可读，先导出一次或改一下路径。」不崩、不死页 | 合理 |
| 空目录（导过但一条都没成） | `moments.isEmpty()` → :136-145 | 「还没扫到已导出的动态。」+ 跳过数（如有） | 合理 |
| 只有脏 txt（`abc.txt` / `not-an-id.txt`） | `parseExportedId==null` → `skipped++`（:74-77） | 空态 +「跳过 N 个无法识别的 txt」，不崩 | 合理（单测覆盖） |
| 正文超大（>64KB） | `readText` 单次 `read(buf)` 封顶 64KB（:109-115） | 列表/详情只显示前 64KB；截断点若落在 UTF-8 多字节中间，末尾 1 个替换符 `�` | 可接受（导出正文正常远小于此） |
| 0 字节图 / 坏图 | `outWidth<=0` → null（:212）；解码失败 → 灰字「图片无法预览：xxx.jpg」 | 占位不崩 | 合理 |
| 目录里只有 `.tmp` 半成品图 | `extOf` 过滤，`tmp ∉ IMAGE_EXTS` | 不计数、不展示 | 合理（单测覆盖） |
| 昵称含括号（`张三(小号)(wxid_a)`） | `displayUser = substringBefore("(")`（:45） | 显示「张三」，丢掉「(小号)」⇒ **昵称显示不全**（不崩） | 小瑕疵，建议改成 `removeSuffix("($wxid)")` 或按最后一个 `(` 切 |
| 昵称解析失败（目录名只有 wxid） | `userDir` 落 `w`（MomentsLogic:142） | 预览行首直接显示裸 wxid | 与 §〇「id 不能单独出现」冲突（低危：导出侧就缺昵称，属数据缺失暴露；建议显示「未知昵称(wxid)」） |
| 纯视频动态 | 视频文件名不在 `IMAGE_EXTS` | 显示「无图」 | 本轮范围外（需求只提图片），可接受 |
| 路径填成上一级 / 下一级 | root 下没有 `user/day` 结构 ⇒ `moments` 为空 | 只显示「还没扫到已导出的动态」，不报层级错误 | 不崩，但用户可能以为导出失败；建议空态文案补一句「目录里应有 昵称(wxid)/日期/ 两层」 |
| root 指向 `/sdcard` 等超大目录 | 全量两层遍历 + 逐 txt 读 | 主线程长耗时（见 V3 观察项），不崩 | 不阻塞，真机避免 |

**与 V1 同源的边界**：真实 txt 有任何头信息时 `m.text` 永不为空 ⇒ 详情里的「（这条动态没有文字）」兜底实际触达不到；
正文为空的那一条会显示 5 行头。修 V1 时一并解决。

[DONE V5]

## V6 单测与变异有效性 —— **PARTIAL（变异有效，但有 1 条弱断言 + 1 处 fixture 失真）**

**7 例逐条判「锁没锁住规格」**

| 用例 | 锁住的行为 | 有效性 |
| --- | --- | --- |
| `scanMissingRootReturnsExistsFalse` | 不存在目录 → `exists=false` + 空列表 + 计数 0 | 有效 |
| `scanReadsNestedStructureAndNegativeSnsId` | 两层结构、负号 snsId、`displayUser` 去括号、`titleOf` 取「首行」、不泄露 wxid | **fixture 失真**：内容手写「第一条\n第二行」，真实 txt 首行是 `snsId=`。断言 `assertFalse(contains("wxid"))` 对头信息同样成立 ⇒ 对 V1 缺陷完全无感，等于把错误假设写进了规格 |
| `imagePrefixMustHaveTrailingUnderscore` | 前缀必须带结尾 `_`；`img_1_10.png` 要命中；`img_12_0.jpg` 不许串 | 有效且是唯一守串图的用例（变异已证：去守卫 → `expected 2 was 3`） |
| `skipsUnrecognizedTxtWithoutCrashing` | 脏 txt 只计数不抛；`999.txt` 合法无图 → 「无图」 | 有效 |
| `onlyImageExtensionsCount` | `.tmp` 不算图 | 有效（正好覆盖导出侧 `.tmp` 半成品） |
| `multipleUsersAndDaysAreAllScanned` | 多用户多日期全扫、`skipped=0` | 有效 |
| `textReadIsCappedForSafety` | 70KB 输入 → 结果长度恰为 65536 | **弱断言**，见下 |

**`textReadIsCappedForSafety` 重点核查（按要求）：**
- 「`read(buf)` 一次读满」是否可靠：`FileInputStream.read(byte[])` 契约允许少读，但对本地常规文件、请求 64KB 时实际总是读满。
  即便少读，断言是 `length == 65536`，只会变**假红**（偶发 flaky），**不会假绿** ⇒ 这条不是「假绿」风险源。
- 真正的假绿点：断言只比长度。若实现改成 `String(buf)`（忽略 `n`、尾部补 65536-70000… 实际是 `String(buf)` 得 65536 个字符，
  后面全是 `\u0000`），长度照样 65536 ⇒ **测试仍绿**，但真机上列表会出现大量空字符/`�`。建议补 `assertFalse(m.text.contains('\u0000'))`
  或断言 `m.text.last() == 'x'`。
- 另外该例只证「读得少」，没证「读得对」：把 `String(buf,0,n,UTF_8)` 换成 `String(buf,0,n,GBK)` 也绿（中文用例缺失）。
  真实 txt 是 UTF-8，且含中文昵称/正文，建议 fixture 带一段中文并断言内容相等。

**变异是否「有语义」**：主会话做的是「去掉前缀结尾下划线 + 去掉纯数字校验」，对应真机错法「只看 `img_<id>` 前缀 ⇒ A 的正文
配 B 的图」，`expected 2 was 3` 正是 `img_12_0.jpg` 被错配进来 ⇒ 变异指向的是用户可见的串图，不是内部计数自嗨。**有效。**
但注意：**数字校验这一半没有独立用例** —— 只删 `.all{it.isDigit()}` 时，因为目录里没有 `img_1_x.jpg` 这类文件，
7 例仍全绿。想锁死它，加一条 `img_1_abc.jpg` 不入列的断言。

**`mkdirs` 修正**：`assertTrue(dir.exists() || dir.mkdirs())`（:26）正确 —— 同一目录第二次创建时 `mkdirs()` 返回 false
（已存在，不是错误），`exists()` 短路掉这个假失败；首次创建（含父目录）由 `mkdirs()` 一把建好。**无误。**

**覆盖缺口（按真机风险排序）**：① 用 `MomentsLogic.renderText` 造 fixture（直接吃掉 V1 缺陷）；② 中文正文/昵称（UTF-8 正确性）；
③ `img_1_x.jpg` 非数字序号；④ `titleOf` 正文为空 / `summaryOf` 超 60 字省略号分支；⑤ 同目录同 id 重复 txt（现在会出两条同 `getItemId`）。

[DONE V6]

## V7 分包 / 档位 / 红线 —— **PASS**

**① 分包下限（`git status` 独立核）**

```
 M docs/派发审计台账.md
 M wxgroup/app/src/main/java/com/lx/wxgroup/ui/Rows.kt
?? wxgroup/app/src/main/java/com/lx/wxgroup/feature/MomentsExportPreviewPage.kt   ← 新建，功能文件 ×1
?? wxgroup/app/src/test/java/com/lx/wxgroup/feature/MomentsExportPreviewTest.kt   ← 新建，测试文件（不计入功能文件）
```

- 功能文件 = **1 个**（`MomentsExportPreviewPage.kt`，220 行，含 `MomentsExportBrowser` 纯逻辑 + `MomentsExportPreviewPage` UI 两层，
  仍是一个 feature 文件，且没有第二个 feature 文件被改）。
- `Rows.kt` 是**共享文件接线**（形参类型收敛 + PATH 行多挂一个按钮），按 §四① :100-102「接线类改动不计数」。
- 测试文件不属功能文件；台账改动不属改动面。
- ⇒ 命中 §四① 表第三行「单一功能文件 / 共享文件」：**实现 lane = 0 合法**，且台账已写明理由（`docs/派发审计台账.md`
  「改动面 = 1 个独立功能文件 → 0 实现 lane 合法」）。**不是**「≥2 文件却 0 lane」的 FAIL 形态。PASS。

**② 档位（产出物判定，不看工作量）**

- 主会话产出物 = 按**已定死的导出目录结构**写只读浏览 UI + 文件解析 + JVM 单测 ⇒ 命中表第二行「按现成判据写代码 / 写单测」= **Flash**，判定成立。
- 本次改动**没有**引入 Hook / 反射 / 判据设计 / 根因推理 / 异步并发时序：`scan` 是同步文件遍历，`Panel.push` 沿用既有异步约定，
  没有新线程、没有回调链推导 ⇒ 不落 Pro 行。
- 复核档位 = 被审改动档位 = **Flash**（§四② :115），与「复核只读」无关 —— 台账已按此登记。
- ⑦ 主会话 Pro 类活：逐项核 → 无。PASS。

**⑥ 交叉复核**：本文件即该动作产物（装机前、只给 diff + 新文件正文、第二视角）。

**红线三档（台账登记 vs 实际）**

| 档 | 台账承诺 | 实际 |
| --- | --- | --- |
| 进入 | 只读；只收 `git diff` + 新文件正文；不跑 gradle / adb / 装机；不改开关 | 复核只用了 `Read`/`grep`/`git diff`/`git status`；**0 次 gradle、0 次 adb**；未改任何开关 |
| 返回 | 只交复核文档，不得自行落码 | 唯一写入 = `docs/_moments_preview_review.md`（`git status` 可核：没有新增其它未跟踪文件） |
| 复位 | 不改任何既有文件与设备状态 | 未 edit 任何源码/台账；`docs/派发审计台账.md` 的 `M` 是主会话本轮写的，非本复核所为 |

**结论**：分包 / 档位 / 红线三项均无违规，无需整改说明。

[DONE V7]

## V8 反向判据 —— **每条都能在屏幕上看见，不是计数自嗨**

| 如果改错了 | 真机上用户看到什么 | 为什么可证伪（不依赖内部计数） |
| --- | --- | --- |
| 前缀去掉结尾 `_`（本轮已变异验证） | 点开「snsId=1」那条，图却是 snsId=12 的 ⇒ **A 的正文配 B 的图** | 两张图不同，肉眼一比即知；`expected 2 was 3` 只是这条错法的影子 |
| `readText` 不封顶 / 用 `readBytes()` | 遇到异常大的 txt（或历史脏文件）点预览卡死甚至 OOM 闪退 | 微信进程退出 = 冷启动，日志里没有 `MOMENTSPREVIEW detail` |
| 详情用 app context 起 `AlertDialog` | 点某条动态 → 面板直接闪退（`BadTokenException`） | 屏幕表现是「点一下就没了」，日志有 `Panel build failed` 之外的崩溃栈 |
| 目录空 / 路径错 | 页面显示一行灰字说明，而不是白屏或黑屏 | 白屏/闪退都是可见失败 |
| **本轮实际存在的错**（V1） | 打开预览 → 每一行都是「张三 · 2026-11-28-2100 · **snsId=-3447438253133393222**」，副标题是「snsId=… 作者=… 时间=… 类型=…」；点进去也从头信息开始 | 一眼可见：**用户想看的正文一个字都没出现在列表里**。这条反证的价值在于它**在 7/7 绿的情况下依然发生**，证明「断言绿」不等于「需求达成」 |

补充一条只读性的可证伪检法（留给真机，本轮不执行）：点开预览前后各记一次
`op=shell` 下目录的 `ls -l`（文件数 + mtime 总和），两者应完全相等；若不等，说明页面偷偷写了盘。

[DONE V8]

---

## 总判 —— **NO-GO**（1 项必修，其余为建议项）

### 必修（P1，修完可重跑定向用例 + 小 diff 复核后装机）

1. **正文解析与真实导出格式脱节**（V1 / V5 / V6 同一根因）
   `MomentsLogic.renderText`（:960-988）写出的每个 txt 都以 5 行头开头（`snsId=` / `作者=` / `时间=` / `类型=` / `---- 正文 ----`），
   而 `MomentsExportBrowser.titleOf`（:93-96）取「首个非空行」、`summaryOf`（:99-104）取「前 60 字」、详情直接显示 `m.text`。
   ⇒ 真机列表每行主标题恒为 `snsId=<id>`、副标题恒为头部字段，**正文不可见**，与需求「看到已导出动态的文本」冲突。

   最小改法：加一个 `bodyOf(text: String): String` —— 若含 `"---- 正文 ----"` 则取其后的内容并 `trim()`，否则原样返回（兼容旧文件/手工文件）；
   `titleOf` / `summaryOf` / 详情文本 / 「（这条动态没有文字）」兜底全部改用它。
   同时补一条**用 `MomentsLogic.renderText(...)` 生成 fixture** 的单测（中文正文 + 带图），断言 `titleOf` 首句是正文、`summaryOf` 不含 `snsId=`。
   复测判据（可自证）：真机点「预览已导出内容」，第一行应显示「昵称 · 日期 · 正文首句」，展开详情第一行是正文。

### 建议（不阻塞装机，建议同批修或记入下轮）

1. `textReadIsCappedForSafety` 是弱断言：只比长度，`String(buf)` 式尾部补 `\u0000` 的实现照样绿。补 `assertFalse(text.contains('\u0000'))` + 中文用例。
2. 数字校验（`.all{it.isDigit()}`）无独立用例：只删这一半仍 7/7 绿。补 `img_1_abc.jpg` 不入列；空序号 `img_1_.jpg` 用 `matches("\\d+")` 收口。
3. `displayUser` 用 `substringBefore("(")` 会截断本身含括号的昵称；建议 `removeSuffix("($wxid)")`。目录名只有 wxid 时预览直接显示裸 wxid，建议显示「未知昵称(wxid)」（§〇 展示口径）。
4. 空输入框点预览会静默回落到 kv 已保存路径（`takeIf{isNotBlank()}`），与按钮注释不符；要么禁用按钮，要么 toast 说明。
5. 空态文案补一句目录结构（`昵称(wxid)/yyyy-MM-dd-HHmm/`），减少「路径填错层 → 以为导出失败」的误解。
6. 主线程 `scan` + 逐张 `decodeFile`：量大时有卡顿风险。建议装机时记录「点预览 → 列表出现」耗时，>500ms 再考虑挪后台线程。

### 已经站得住的部分（不需要动）

- 只读性（V2）硬成立：全文件唯一 kv 调用是 `getString`，无写/删/广播/触发导出。
- 串图守卫（V1/V6）方向正确且变异已证有效：`img_<id>_` 结尾下划线 + 纯数字序号，`img_12_0` 不会配给 `snsId=1`，负 snsId 正常。
- 接线（V4）语义等价、默认值安全、快照顺序无竞态、`Panel.push` 异步不与 input dialog 抢窗口。
- 生命周期（V3）同构于 4 处既有栈页，`decodeThumb` 折半与降级都不会崩。
- 分包 / 档位 / 红线（V7）无违规。

[DONE ALL]
