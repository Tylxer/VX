# 复核结论

- 复核对象：`wxgroup/app/src/main/java/com/lx/wxgroup/feature/MomentsExportPreviewPage.kt`（586 行 diff：平铺列表 → 三级 `PanelPage`）
  + `wxgroup/app/src/test/java/com/lx/wxgroup/feature/MomentsExportPreviewTest.kt`（+6 例）
  + 上下文：`ui/Panel.kt`（页面栈）、`ui/Rows.kt`（`link` / `note`）、`ui/UiKit.kt`（`listView` / `widen`）
- 只读声明：本轮未跑 gradle、未执行 adb、未改 `app/src/main`、`app/src/test` 下任何文件；本文件是唯一写入产物。
- 判定依据：静态读全量代码 + 与仓库内**同类页面的既有实现**做一致性比对（`PickerPage.kt` / `GroupManagerPage.kt` / `MemberPage.kt`），不重复跑构建。

## 判定：**NO-GO**

阻塞项 1 个（P1，非崩溃，但直接废掉「列表可滚动」这个前提），修法 3 行。修完即可 GO，其余为观察项。

---

## 阻塞项

### P1-1 `rowsList` 漏了「禁止父容器拦截竖向手势」，三级列表在 Panel 里滚不动

- 位置：`wxgroup/app/src/main/java/com/lx/wxgroup/feature/MomentsExportPreviewPage.kt:332-348`（`rowsList`），三个页面 `:554` / `:594` / `:626` 全部走它
- 现象：
  - `UiKit.listView(ctx, 0.52f)`（`ui/UiKit.kt:123`）给 ListView 定的是**屏幕高度的固定像素**，而它被塞进 `Panel` 的 `ScrollView`（`ui/Panel.kt:126`，视口 0.62×屏高）。
  - `ScrollView.onInterceptTouchEvent` 在 `ACTION_MOVE` 超过 touchSlop 后**不看自己能不能滚**就直接 `mIsBeingDragged = true`，子 View 会收到 `ACTION_CANCEL`。于是：手指按住列表往上划 → 外层 ScrollView 先吃掉手势 → 列表只挪了它自己那点余量（内容比视口高约 0.05~0.1×屏高）就停住。
  - 预估可见行数：行高 ≈ 11+11dp padding + 16sp 标题 + 13sp 副标题 ≈ 60dp；0.52×屏高在 2.75 密度 / 2400px 屏上 ≈ 1248px ≈ **7.5 行**。好友 >8 人、当天动态 >8 条（都很常见）时**后面的行永远看不到**。
  - 这不是推测：本仓库另外两个「ListView 挂在 Panel 的 ScrollView 里」的页面都写了同一段拦截，且注释写明了原因 —— `feature/PickerPage.kt:144-148`、`feature/GroupManagerPage.kt:44-48`（原文：「ListView 嵌在 Panel 的 ScrollView 里，不拦一下父容器会抢走竖向滑动」）。唯一没写的 `MemberPage.kt:52` 是因为它的 ListView 直接挂在裸 `AlertDialog` 里、没有 ScrollView 祖先。
- 建议改法（加在 `rowsList` 里 `list.adapter = …` 之后，一处覆盖三级）：

```kotlin
// ListView 嵌在 Panel 的 ScrollView 里，不拦一下父容器会抢走竖向滑动（同 PickerPage / GroupManagerPage）
list.setOnTouchListener { v, _ ->
    v.parent?.requestDisallowInterceptTouchEvent(true)
    false
}
```

---

## 观察项 P2

### P2-1 每次 render 都重扫磁盘：从二级返回一级会再做一次全量 `scan()`
- 位置：`MomentsExportPreviewPage.kt:521-525`
- 现象：`Panel.render()`（`ui/Panel.kt:197-208`）每次都会 `page.build(ctx)` 重建，而一级的 `build` 里第一件事是 `MomentsExportBrowser.scan(path)` —— 全目录 `listFiles` + 逐 txt 读 64KB。改造前一级只有「压入一次」，现在 `lv2 → 返回` 也会再扫一遍。导出目录若挂在慢存储 / 好友数上百，回退一次就是几十到几百 ms 主线程阻塞（`readText` 明确在主线程）。
- 建议：把 `result` 缓存在页面实例上（`private var cached: ScanResult? = null`，`build` 里 `cached ?: scan(path).also { cached = it }`），或把扫描结果随页面构造传入。

### P2-2 `MomentsPreviewUi` 单例持有 Activity 型 `AlertDialog`，Activity 被销毁时是真泄漏
- 位置：`MomentsExportPreviewPage.kt:356-359`（`playingDialog` 字段）、`:482`（赋值）
- 现象：`object` 是进程级静态，`playingDialog` 持有 `AlertDialog → Context`（`HostContext.activity()` 的宿主 Activity）。`OnDismissListener` 里会清空（`:477-480`），正常路径没问题；但宿主 Activity 在视频弹窗还开着时被销毁（微信被系统回收页面、`MMActivity` finish、深色模式/转屏重建）时，字段仍指向已销毁 Activity 的 Window ⇒ `WindowLeaked` + 直到进程退出才释放。互斥语义本身没问题（先 `dismiss` 再赋值，顺序正确，`if (playingDialog === dlg)` 的守卫也写对了）。
- 建议：不阻塞本轮。若要收口，在 `Panel` 的 `OnDismissListener`（`ui/Panel.kt:181`）里顺手调一个 `MomentsPreviewUi.release()`（`playingDialog?.dismiss(); playingDialog = null`），把「面板关了还留着浮动播放器」这条路径也堵死。

### P2-3 `UserGroup.dayCount` 是 `get()`，每次行绑定都重算一遍 `dayGroups`
- 位置：`MomentsExportPreviewPage.kt:98`，调用点 `:222`（`userFolderSubtitle` → 每行 `getView`）
- 现象：一级列表滚动时，每绑一行就对**该成员全部动态**做一次 `groupBy` + 两次排序（O(n log n)）。单个成员 5000 条时一行约 1ms 级，滚动会有可感的掉帧；100 个成员就是 100 次重复计算。
- 建议：`UserGroup` 里改成 `val dayCount: Int = MomentsExportBrowser.dayGroups(moments).size`（放 body，不进 `equals`），构造时算一次。

---

## 观察项 P3（单测质量为主）

### P3-1 `dayGroupsDoesNotMergeSameDayOfDifferentUsers` 是**恒真**用例，锁不住任何东西
- 位置：`MomentsExportPreviewTest.kt:366-378`
- 问题：三条断言在「`dayGroups` 只按 `dayDir` 分组」的现状下无论怎么改都绿：
  - `groups.size == 2` 测的是 `groupByUser`；
  - `groups.map { dayGroups(it.moments).size } == [1,1]`：每组只有 1 条动态，任何实现都返回 1；
  - `groups.sumOf { it.dayCount } == 2`：`dayCount` 本身是逐组调的，跨成员合并的错误**根本走不到**这里。
- 用例名/注释承诺的是「锁住『先 groupByUser 再切日期』的契约」，但它连 `dayGroups(混着两人的列表)` 都没调用过。真正能锁住这条危险的写法只有一条：显式断言「混着传会合并成 1 个文件夹、count==2」——把 hazard 本身钉住，将来谁把 UI 改成先 `dayGroups(result.moments)` 就会在 review 里被这条用例点出来。
- 建议：改名为 `dayGroupsMergesMixedUsersIfMisused` 并断言 `dayGroups(两人混合).size == 1 && [0].count == 2`，注释写明「所以调用方必须先 groupByUser」。

### P3-2 `assertEquals(group.dayCount, days.size)` 两侧是同一个表达式（自证）
- 位置：`MomentsExportPreviewTest.kt:363`
- 问题：`UserGroup.dayCount` 的实现就是 `dayGroups(moments).size`（main:98），`days.size` 也是 `dayGroups(group.moments).size` —— 断言 `f(x) == f(x)`。注释说「成员行上写的 N 天必须等于真正点进去看到的文件夹数」，但改错了实现这条照样绿。
- 建议：换成字面量 `assertEquals(2, group.dayCount)`（fixture 确实是 2 天），或断言 `group.moments.map { it.dayDir }.distinct().size`。

### P3-3 「副标题宽度上限」用例测不到宽度
- 位置：`MomentsExportPreviewTest.kt:415`（`assertTrue(sub.length <= 40)`），注释见 `:411`、`:566`
- 问题：40 个字符在 13sp 下最多 ≈ 520dp，而 `Rows.link` 副标题的可用宽度只有 ≈ 290dp（屏宽 411dp × 0.95 弹窗 − 弹窗内边距 − 行内 14dp×2 − 箭头约 16dp）。这条断言比真实约束宽了近一倍，等于没测。而且 `TruncateAt.END` 是**渲染期**行为，字符串层面的 `contains` 无论如何都测不出来。
- 补充：按实测预算估算，当前文案（`"2 天 · 2 条 · 1 视频 · 11-28 10:00"` ≈ 30 字符 / ≈ 200dp；最坏 `"128 天 · 1234 条 · 123 视频 · 11-28 10:00"` ≈ 260dp）**不会被截断**，计数打头也保证了「先丢日期不丢计数」。也就是说功能没问题，只是用例没锁住它。
- 建议：把弱断言换成「尾部日期必须完整」的形态断言 `assertTrue(sub.endsWith("11-28 10:00"))`（省略只会砍尾），并把 `<= 40` 收紧到 `<= 32`。

### P3-4 `shortDay` 对「16 字符 + 第 4/7 位是 `-`」的非日期目录会误切
- 位置：`MomentsExportPreviewPage.kt:235-239`
- 现象：`prettyDay` 认不出就原样返回，随后按「长度 16 且 [4]/[7] 是 `-`」直接 `substring(5)`。`"abcd-ef-gh-ijkl"`、`"2026-10-24-2212x"` 这类目录名会被切成 `"ef-gh-ijkl"` / `"-10-24-2212x"`。概率极低（目录名由导出侧定死），但判据可以更硬：把 `full[10] == ' '` 也加上即可，一行。
- 建议：`if (full.length == 16 && full[4] == '-' && full[7] == '-' && full[10] == ' ')`。用例补一条 `assertEquals("abcd-ef-gh-ijkl", shortDay("abcd-ef-gh-ijkl"))`。

### P3-5 非标准 `dayDir` 混排会被排到「最新」位置，无提示
- 位置：`MomentsExportPreviewPage.kt:200-203`（`sortedByDescending { it.dayDir }`）
- 现象：`yyyy-MM-dd-HHmm` 定长 ⇒ 字典序倒排成立（这条没问题）。但手工目录/旧格式目录混进来时，`'手'(U+624B) > '2'(U+0032)` ⇒ 中文目录名会排在**最前**，被当成「最新的一天」。
- 建议：不阻塞。若要稳，二级页把 `prettyDay(d) == d.dayDir`（非标准）的目录统一排到最后。

### P3-6 二级页 `days.isEmpty()` 是死分支
- 位置：`MomentsExportPreviewPage.kt:587-592`
- 现状：注释已自认「正常不可能为空」。保留作兜底可以接受，但注意此时上面那行统计 note 已经 add 过（`:579-585`），空态会显示「0 个日期文件夹 · 0 条动态 · 无图」+ 提示语两行，读起来有点重复。建议空态直接 return，别先 add 统计行。

### P3-7 连点成员/日期行会重复 push 同一页
- 位置：`MomentsExportPreviewPage.kt:560`、`:600`
- 现象：`Panel.push` 是 `mainHandler.post`（`ui/Panel.kt:73-86`），没有「同页去重」。快速双击一行 ⇒ 栈里出现两个同页，返回键要按两次才回到上一级（表现为「按了返回没反应」）。属既有机制，非本次引入，但三级导航后触发面变大。
- 建议：不阻塞。若要修，`Panel.push` 里判断 `stack.lastOrNull()?.javaClass == page.javaClass` 则替换而非追加。

### P3-8 三级行「标题 = 正文首句」「副标题 = 计数 · 正文首句」，纯文字动态会重复同一句
- 位置：`MomentsExportPreviewPage.kt:630-631`（`lineTitleOf` + `summaryOf`）
- 现象：老平铺列表就这样，但那时行内还有成员/时间信息；现在上下文都上移到文件夹标题，纯文字动态会显示成
  `今天天气真好` / `无图 · 今天天气真好`，副标题那半句是纯冗余。
- 建议：`summaryOf` 在「无媒体且摘要等于标题」时只返回 `mediaText`，或三级行副标题直接用 `mediaText` + 时间。

---

## 已确认通过（按 team-lead 给的 8 项逐条）

| # | 检查项 | 结论 | 依据 |
|---|---|---|---|
| 1 | `AbsListView.setupChild` 强转 | **PASS** | 三级列表**唯一**出口是 `rowsList`（`:332-348`），`getView` 里在 `bind` 之后无条件 `v.layoutParams = AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)`（`:340-343`）；全文再无第二个 `list.adapter =`，也无 `addHeaderView`。详情弹窗里的 `Rows.link`（`:393-398`）挂在 `LinearLayout`（`inner`）上，保留 `LinearLayout.LayoutParams` 才正确 —— 没有被误塞进 ListView。 |
| 2 | Panel 栈 / `title` 取值时机 | **PASS** | `MomentsDayFoldersPage.title`（`:574`）、`MomentsDayMomentsPage.title`（`:615`）只读 `val` 字段（`group.displayUser` / `day.dayDir`），无 Context、无 IO；`render()` 在 `post` 之后于主线程同步读取（`ui/Panel.kt:201`）后再 `build`，不存在「先读标题后赋值」。`LogX.d("Panel push ${page.title}")`（`:83`）同样安全。 |
| 3 | `dayGroups` 语义边界 | **PASS**（口径正确） | UI 侧三个调用点全部是单成员入参：`:577`（`group.moments`）、`:627`（`day.moments`）、`:98`（`dayCount` 也用 `group.moments`）；一级只展开成员、不展开日期，**没有**「跨成员合并」的路径。排序依赖 15 位定长 `yyyy-MM-dd-HHmm`，字典序倒排成立；脏目录名只影响排序位置（见 P3-5），不影响正确性。 |
| 4 | 副标题宽度 | **PASS**（功能层面） | 可用宽度 ≈ 290dp；`userFolderSubtitle` 最坏 ≈ 260dp、`dayFolderSubtitle` 最坏 ≈ 240dp，均不触发省略；且计数在**最前**，即使超宽也是先丢尾部日期。问题只在单测没锁住（P3-3）。 |
| 5 | 播放器互斥 / 泄漏 | **PASS**（语义） | `playVideo` 先 `dismiss` 旧弹窗（旧弹窗的 `OnDismissListener` 同步 `stopPlayback()` 并置空，`:477-480`），再建新弹窗；`playingDialog = dlg` 在 `dismiss` 之后赋值，`===` 守卫避免「后建的被前一个的 dismiss 回调清掉」。泄漏仅剩 P2-2 的极端路径。 |
| 6 | `rowsList` 泛型 / BaseAdapter 契约 | **PASS** | `getItem` 返回 `Any` 覆盖 Java `Object`（平台类型）合法；`getItemId = position`、默认 `hasStableIds=false`，一致。数据是 `build` 时的快照且 `build` 每次新建 adapter ⇒ 不需要 `notifyDataSetChanged`，也没有「改数据后界面不刷新」的路径。不复用 `convertView` 的取舍在注释里交代过，可接受。 |
| 7 | 空态 / 边界 | **PASS** | 目录不存在（`:528-531`）、扫不到动态（`:532-542`）、二级空（`:587-592`）、`dayDir` 非标准（`prettyDay`/`shortDay` 原样返回，`:242-248`）、图片解码失败（`:370-374`）、视频不存在（`setOnErrorListener`，`:463-467`）都有可读提示，均无 `!!` / 强转 / 越界。三级页 `day.moments` 由构造保证非空，无独立空态但不可达。 |
| 8 | 单测有效性 | **部分 FAIL**（P3-1/2/3/4） | 6 例里 `dayFolderSubtitleAddsUpMedia`、`mediaTextWordingCoversFourCombinations`、`shortDayKeepsYearForNonStandardNames`、`dayGroupsSplitsByDayDescAndKeepsEveryMoment`（能杀掉 `sortedBy{snsId}` / 升序 dayDir 两种变异）是有效的；另 1 例恒真（P3-1）、1 例自证（P3-2）、1 例宽度断言过弱（P3-3）。 |

---

## 附：静态编译面核对（未跑 gradle，仅人工）

- 新增 import 全部有使用：`Bitmap`、`ListView`、`Panel`；`ScrollView` / `ImageView` / `VideoView` / `MediaController` / `Uri` / `FrameLayout` / `AlertDialog` 随实现迁入 `MomentsPreviewUi` 后仍在使用 ⇒ 无未用 import 导致的 lint 噪声（`app/build.gradle.kts` 未开 `allWarningsAsErrors`，`lint.abortOnError=false`，即便有也只是告警）。
- 可见性：`rowsList` 是**文件级 private**，三个页面同文件 ⇒ 可访问；`MomentsPreviewUi` 是 `internal object`，只在方法体内被引用，不会触发「public API 暴露 internal 类型」错误；旧 `showDetail/showBigImage/playVideo/sizeText/decodeThumb` 由 `private` 改 `fun` 后，全仓库无外部调用者（已 grep 确认），不留悬空引用。
- `Rows.link(ctx, title, subtitle) { … }` 尾随 lambda 与默认参数 `subtitle = ""` 组合正常；`rowsList(ctx, groups) { g -> … }` 的 `T` 推断为 `UserGroup` / `DayFolder` / `Moment`，与 `List<T>` 实参一致。
