# 复验结论

- 复验对象（逐条对照 `docs/_moments_folders_review.md` 的编号）
  - `wxgroup/app/src/main/java/com/lx/wxgroup/feature/MomentsExportPreviewPage.kt`
  - `wxgroup/app/src/test/java/com/lx/wxgroup/feature/MomentsExportPreviewTest.kt`
  - 比对基座：`feature/PickerPage.kt:144-148`、`feature/GroupManagerPage.kt:44-48`、`ui/Rows.kt:125-137`、`ui/Panel.kt:126/197-208`、`ui/UiKit.kt:123-132`
  - 触摸派发判定依据：本机 `Android/Sdk/sources/android-35` 的 `View.java` / `ViewGroup.java` / `AbsListView.java` / `ScrollView.java` 原始实现（不是凭记忆）
- 只读声明：未跑 gradle、未执行 adb、未修改 `app/src/main` 与 `app/src/test` 下任何文件；本文件是唯一写入产物。

## 判定：**NO-GO**

上轮唯一的阻塞项 P1-1 **代码加了、字面一致、位置也对，但在这个页面上等于没加** —— 监听器不会被回调，列表依旧滚不动。
其余 6 条（P2-1 / P2-3 / P3-1 / P3-2 / P3-3 / P3-4）全部已修，其中 P3-2 留了 1 行冗余自证断言（不阻塞）。修 P1-1 约 5 行，改完即可 GO。

---

## 逐条核对

### P1-1 —— **修歪了（形式上照抄，机制上无效）**

- 已就位部分（都对）：
  - `MomentsExportPreviewPage.kt:354-357` 加了 `list.setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }`；
  - 位置在 `adapter` 赋值（`:338-350`）之后、`return list`（`:358`）之前 —— 符合要求；
  - 写法与 `PickerPage.kt:144-148`、`GroupManagerPage.kt:44-48` 逐字一致。
- 无效的原因（本页与那两个页面**行的可点性不同**，同一个 hack 在那边生效、在这里不生效）：
  - 本页每一行都是 `Rows.link(...)`（`:578` / `:618` / `:650`），而 `Rows.link` 最后一行是 `row.setOnClickListener { onClick() }`（`ui/Rows.kt:135`）⇒ **行根 View 自己就是 clickable，是触摸目标**，点击不再依赖 ListView 的 item 选择。
  - `AbsListView.onInterceptTouchEvent` 对普通 `ACTION_DOWN` 返回 `false`（`AbsListView.java:4774-4808` 只对 `TOUCH_MODE_OVERFLING/OVERSCROLL/FLING` 返回 true，其余 `break` → `:4851 return false`）⇒ DOWN 直接派给行。
  - `ViewGroup.dispatchTouchEvent` 只有在 **`mFirstTouchTarget == null`**（没有子 View 消费）时才把事件派给自己（`ViewGroup.java:2792-2795`）；而 `OnTouchListener` 只在 `View.dispatchTouchEvent → performOnTouchCallback` 里被调用（`View.java:16431`、`:16455-16465`）。
  - 结论：手指落在行上（= 列表的 100% 面积）时，事件目标是行，**ListView 的 `mOnTouchListener` 一次都不会执行**，`requestDisallowInterceptTouchEvent` 从未发出。
  - 外层 `ScrollView.onInterceptTouchEvent` 依旧在 `yDiff > mTouchSlop` 时无条件 `mIsBeingDragged = true`（`ScrollView.java:690-703`，不看自己能不能滚、也不问子 View）⇒ 行收到 `ACTION_CANCEL`，列表只挪自己那点余量。上轮 P1-1 描述的现象**原样保留**（>8 行时后面的行看不到）。
  - 唯一能触发这行监听器的地方是列表里的**空白区**（条目没铺满 0.52×屏高时，下方空白不属于任何子 View）——即「正好不需要滚的时候它才生效」。
  - 旁证：`GroupManagerPage` 的行根 View 也没有 `setOnClickListener`（走 `setOnItemClickListener`，`:51`），`PickerPage` 的行根 `ItemRow` 同样没有、且子 `CheckBox` 显式 `isClickable = false`（`PickerPage.kt:479-485`）——那两个页面里 ListView 才是触摸目标，所以那 3 行在它们那里是真有效的。本页照抄的前提不成立。
- 顺带：`AbsListView.startScrollIfNeeded` 自己会 `parent.requestDisallowInterceptTouchEvent(true)`（`AbsListView.java:3661`），但那条路径要求 ListView 先收到 MOVE —— 已经被外层 ScrollView 抢走，来不及。
- **结论：P1-1 未修复。** 另外 `:351-353` 的注释（「与 PickerPage / GroupManagerPage 同一写法…点击照常派发给行」）读起来像已生效，实际是死代码，属误导性注释，应连同改法一起改掉。

- 建议改法（最小改动，只动 `rowsList`，保持行点击语义不变）：

```kotlin
override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
    val v = bind(rows[position])
    v.layoutParams = AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    // 行是 Rows.link ⇒ 行自己 clickable、是触摸目标，挂在 ListView 上的
    // OnTouchListener 根本不会被回调（ViewGroup.java:2792 只有 mFirstTouchTarget==null 才派给自身），
    // 所以 disallow 必须由行自己发；返回 false ⇒ 不消费，onTouchEvent 照常派发点击。
    v.setOnTouchListener { vv, _ ->
        vv.parent?.requestDisallowInterceptTouchEvent(true)
        false
    }
    return v
}
```

  - 挂在行上的监听器对同一手势的**每个**事件都会回调，重复 `requestDisallowInterceptTouchEvent(true)` 是幂等操作，开销可忽略；
  - ListView 自身滚动不受影响：超过 slop 后 ListView 会从行手里抢走手势（行收到 CANCEL），因此「滑动不会误点行」这条仍然成立；
  - `list.setOnTouchListener` 那 3 行可以删（纯空白区才生效），保留也无害，但注释必须改。
- 备选（更彻底但改动更大）：行改成不可点、用 `list.setOnItemClickListener` + `rowsList(ctx, rows, onClick = { … })`，与 PickerPage 完全统一，那样现有那 3 行就自动生效。

### P2-1 扫描缓存 —— **已修**

- `:539-540` 加了 `cachedPath` / `cached`；`:545-546`：
  `cached?.takeIf { cachedPath == path } ?: scan(path).also { cachedPath = path; cached = it }`
- 失效条件覆盖「路径变了」（`cachedPath == path` 不等即重扫）；`overridePath` 为空时回落到 `Kv`，路径来源与之前一致。
- 作用域核对：`also` 挂在 `scan(path)` 上（非空返回值），`?:` 优先级低于函数调用链 ⇒ `.also{}` 只在真正扫描时执行，`cached = it` 写入的是非空的 `ScanResult`，**不会把 null 写进缓存**；缓存命中时不会误改 `cachedPath`。
- 次要：`scan` 自身不抛异常（`root.isDirectory` 先判），无「异常导致缓存半写」的路径。

### P2-3 `dayCount` —— **已修，无编译/equals 隐患**

- `:98` `val dayCount: Int by lazy { MomentsExportBrowser.dayGroups(moments).size }`。
- 语义等价：原实现 `moments.map { it.dayDir }.distinct().size` 与 `groupBy(dayDir).size` 同值，未改变「N 天」含义。
- 编译：委托属性写在 data class **body**（不是主构造参数）是合法的，`lazy` 由 `kotlin` 默认导入，无需新增 import；未开 `explicitApi` 之类的额外约束。
- equals/hashCode/toString：只由主构造参数生成，`dayCount`（含 `Lazy` 委托对象）不进 equals ⇒ 无「缓存计算后 hashCode 变化」的问题。
- `copy()`：`groupByUser` 撞名分支 `g.copy(displayUser = g.userDir)`（`:185`）得到**新实例**，其 `lazy` 未初始化，首次访问重算一次（每组最多多算一次，且只发生在真撞名的少数成员上）⇒ 行为正常，不会出现「copy 后 dayCount 变成默认值/抛异常」。
- 构造点 `UserGroup(dir, displayUser, sorted)`（`:177`）仍是 3 个位置参数，未受影响。
- 唯一代价：默认 `lazy` 是 `SYNCHRONIZED` 模式，单次访问有一次锁开销 —— 相对 O(n log n) 的分组可忽略。

### P3-1 恒真用例 —— **已修**

- 用例已改名 `dayGroupsMergesMixedUsersIfMisused`（`:369`），确实把**两个人的动态混着**传进 `dayGroups`（`:376-378`），并断言 `size == 1`（`:379`）、`count == 2`（`:380`）、组内 `userDir` 去重后为 2（`:381`）—— 把 hazard 本身钉住了，注释也写明「所以调用方必须先 groupByUser」。

### P3-2 自证断言 —— **已修（残留 1 行冗余，不阻塞）**

- `:364` 已改成字面量：`assertEquals("…共 2 天", 2, group.dayCount)` ⇒ 改坏 `dayCount` 实现这条会红。
- 残留：`:365` `assertEquals(group.dayCount, days.size)` 仍是 `f(x)==f(x)`。但它已被 `:355`（`days.size == 2` 字面量）与 `:364` 双重兜住，任何一侧改错都会先在前两行报红，因此**不再具备「改错仍绿」的漏洞**，只是冗余。建议顺手删掉，避免下次 review 又误判成自证。

### P3-3 宽度断言 —— **已修**

- `:425` 收紧为 `sub.length <= 32`（fixture 实际长度 31：`2 天 · 2 条 · 1 视频 · 11-28 10:00`），约束到了真实量级。
- 加了形态断言：`:422` 尾部日期完整 `contains("11-28 10:00")`，`:423` `assertFalse(sub.contains("2026-"))`（「不带年份」）⇒ 若有人把 `shortDay` 改回 `prettyDay`，这两条会立刻红。

### P3-4 `shortDay` 形状校验 —— **已修**

- `:240` `if (full.length == 16 && full[4] == '-' && full[7] == '-' && full[10] == ' ')`，第 10 位空格校验到位，注释也解释了要防的那类目录名。
- 用例 `:434` `assertEquals("2026-10-24-abcdx", shortDay("2026-10-24-abcdx"))` —— 该串长度 16、`[4]/[7]/[10]` 均为 `-`，在新判据下不再被切成 `"-10-24-abcdx"`；`:430-432`、`:435` 覆盖了正常 15 位目录 / 10 位日期 / 纯中文目录三种形态，未回归。

---

## 新引入问题

1. **无点击回归（明确排除）**：`OnTouchListener` 返回 `false` 在语义上等于「不消费」，框架随后才走 `View.onTouchEvent` → `performClick`；而本页更极端 —— 那个监听器**根本没被调用**，所以点行、点箭头、进下一级全部照旧（这也是它无效的另一面）。修好之后（把 disallow 挂到行上）同样不会影响点击。
2. **缓存没有对用户交代**（观察，不阻塞）：`:549` / `:585` 两条 note 只说了「导出目录」「只读」，没提「这是进入时的快照」。导出进行中开着本页时会一直显示旧计数/旧「还没扫到」文案（`:554-563` 的空态也被缓存），用户可能以为「导出没成功 / 数据丢了」。建议在页脚 note 追加一句「数据为本页打开时的快照，重新进入可刷新」；若要更稳，在 `Panel.pop()` 回到本页时把 `cached` 置空（但 `Panel` 是公共容器，不建议为此改它）。
3. **误导性注释**（见 P1-1）：`:351-353` 声称「与 PickerPage / GroupManagerPage 同一写法」并把「返回 false 不影响点击」写成了结论，但没写清那两页的行不可点、本页的行可点 —— 这是本轮最容易被下一个人当成「已修」而略过的地方，必须随修法一起改。
4. `by lazy` 与 `copy()`：已核对，无异常（见 P2-3）。

## 剩余观察项（上轮即不阻塞，本轮确认仍未处置，维持不阻塞）

- P2-2 `MomentsPreviewUi.playingDialog` 持有 Activity 型 Dialog：全仓库 grep 无 `release()` 调用，`ui/Panel.kt:181` 的 `OnDismissListener` 也只清自己的字段 ⇒ 面板关闭时浮动播放器仍存活；Activity 销毁仍是 `WindowLeaked`。属既有泄漏，不列入本轮阻塞。
- P3-5 非标准 `dayDir` 排序仍会排到最前（`:203` `sortedByDescending { it.dayDir }` 未变）。
- P3-6 二级页空态仍先 add 统计行再 add 空态提示（`:601-614` 未变），文案重复。
- P3-7 `Panel.push` 无同页去重（`ui/Panel.kt:73-86` 未变），连点仍会压两层。
- P3-8 三级行 `summaryOf` 仍会与标题重复（`:653` 未变）。

## 复核方法说明

本轮结论全部来自静态读码 + framework 源码逐行核对；没有真机验证（按要求不跑 adb）。P1-1 的「监听器不被回调」在源码层面是确定性结论（`ViewGroup.java:2792` / `AbsListView.java:4774-4808` / `View.java:16455-16465` 三处闭合），不依赖设备差异。若 team-lead 想用一次真机点击做终验，验收点很明确：好友数 ≥ 10 时，从一级页按住列表往上划，看第 9 行以后能否露出。
