package com.lx.wxgroup.feature

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.VideoView
import com.lx.wxgroup.ui.Panel
import com.lx.wxgroup.ui.PanelPage
import com.lx.wxgroup.ui.Rows
import com.lx.wxgroup.ui.UiKit
import com.lx.wxgroup.util.LogX
import java.io.File
import java.util.Locale

/**
 * 朋友圈「已导出内容」只读预览（需求：朋友圈-路径 增加预览）。
 *
 * 导出的目录结构由 [MomentsLogic.exportDir] 定死：
 *   `<root>/昵称(wxid)/yyyy-MM-dd-HHmm/<snsId>.txt + img_<snsId>_<i>.ext + vid_<snsId>_<i>.mp4`
 * 本页按这个结构扫描并展示，**全程只读**：不改文件、不删、不重建索引、不碰数据库。
 *
 * 拆两层的原因：
 * - [MomentsExportBrowser] 只吃 `java.io.File`，不 import 任何 Android 类 ⇒ 可 JVM 单测；
 * - 三张页面（成员 / 日期 / 动态）只负责画 UI + 解码缩略图 + 播放视频。
 *
 * 导航结构（R97 用户要求改成「文件夹」式，而不是一页平铺展开）：
 * ```
 * 成员文件夹  →  日期文件夹  →  当天动态列表  →  详情弹窗（图/视频）
 * ```
 * 三级各自是独立的 [PanelPage]，由 [Panel] 的页面栈承载返回。
 */
object MomentsExportBrowser {

    /** 单条动态正文最多读这么多字节，防止一个异常大文件把预览页拖死 */
    const val MAX_TEXT_BYTES = 64 * 1024

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")

    /**
     * 视频扩展名。⛔ 必须与 [MomentsLogic.fileNameFor] 的落盘规则一致
     * （那边 `VIDEO_EXTS = mp4/mov/m4v`，且前缀按**最终扩展名**定 `vid_`），
     * 否则导出写了 `vid_xxx.mp4` 而预览不认，视频在列表里整条消失。
     */
    private val VIDEO_EXTS = setOf("mp4", "mov", "m4v")

    data class Moment(
        val snsId: Long,
        val userDir: String,
        val dayDir: String,
        /**
         * 账户键，由 [accountKeyOf] 从 [userDir] 反解。
         *
         * 好友改昵称后历史导出会留下 `张三(wxid_a)` 与 `张三改名(wxid_a)` 两个目录，
         * 它们是**同一个人**；按 [userDir] 分组会并排显示成两个人，所以分组只认这个键。
         */
        val accountKey: String,
        val text: String,
        val images: List<File>,
        val videos: List<File> = emptyList(),
    ) {
        /** 列表只显示昵称，不把括号里的 wxid 摊给用户（§〇：不许只报 wxid） */
        val displayUser: String
            get() {
                if (userDir == MomentsLogic.UNKNOWN_USER) return "未知用户"
                // 只有 "昵称(wxid)" 才剥；用 lastIndexOf 兼容昵称本身含括号（"张(三)(wxid_a)"）
                if (userDir.endsWith(")")) {
                    val i = userDir.lastIndexOf('(')
                    if (i > 0) return userDir.substring(0, i)
                }
                // 目录名只有 wxid（导出时没拿到昵称）：标注为未知昵称，不裸报
                if (userDir.startsWith("wxid_")) return "未知昵称($userDir)"
                return userDir
            }
    }

    data class ScanResult(
        val root: String,
        val exists: Boolean,
        val moments: List<Moment>,
        val txtCount: Int,
        val skipped: Int,
        val imageCount: Int,
        val videoCount: Int = 0,
    )

    /** 按成员聚合后的一组：成员外层、时间内层（需求：「按成员/时间分类显示」） */
    data class UserGroup(
        /**
         * 组内**最新**那条动态所在的目录名（好友改过昵称时就是新昵称那个目录）。
         * 同一个 accountKey 可能对应多个目录，但对外只暴露这一个，保证行标题/日志确定。
         */
        val userDir: String,
        val displayUser: String,
        /** 已按 dayDir 倒序（同一天内按 snsId 倒序）排列 */
        val moments: List<Moment>,
    ) {
        val dayCount: Int by lazy { MomentsExportBrowser.dayGroups(moments).size }
        val latestDay: String get() = moments.firstOrNull()?.dayDir.orEmpty()
        val videoCount: Int get() = moments.sumOf { it.videos.size }
        val imageCount: Int get() = moments.sumOf { it.images.size }
    }

    /**
     * 日期文件夹：某成员在某个 `yyyy-MM-dd-HHmm` 目录下的全部动态。
     *
     * 对应磁盘上真实存在的那一级目录（一个导出批次），所以「日期文件夹」不是 UI 虚构层，
     * 点进去看到的就是这个目录里的 txt + 图片 + 视频。
     */
    data class DayFolder(
        val dayDir: String,
        /** 同一目录内按 snsId 倒序 */
        val moments: List<Moment>,
    ) {
        val count: Int get() = moments.size
        val imageCount: Int get() = moments.sumOf { it.images.size }
        val videoCount: Int get() = moments.sumOf { it.videos.size }
    }

    /**
     * 把「同一好友的不同目录」映射到同一个键：`张三(wxid_a)` 与 `张三改名(wxid_a)` ⇒ 都是 `wxid_a`。
     *
     * 规则（按顺序）：
     * 1. **最后一对**括号里的内容（昵称本身可能带括号，`张(三)(wxid_a)` 必须取 `wxid_a`，不能取 `三`）；
     * 2. 目录名本身没有括号、就是个 `wxid_xxx`（早期版本没拿到昵称）⇒ 用它自己，于是和 `某人(wxid_xxx)` 天然同键；
     * 3. 反解不到（`unknown` / 纯昵称目录 / 无括号且不像 wxid）⇒ **用目录名自身**。
     *
     * ⛔ 第 3 条只能是「各自为键」，不能落到一个公共的占位键：不认识的目录互相合并 =
     * `李四` 和 `手写目录` 的动态被并到一个人名下（比重复显示更糟，等于数据串台）。
     * ⛔ 括号内容必须是账号形状才算 wxid：昵称本身以括号结尾而 wxid 缺失时
     * 目录会是 `张(三)`，把里面的「三」当键会让 `李(三)` 也并进来。
     *
     * 判据唯一真源在 `MomentsLogic.wxidFromDirName`（内部走 `isWxidShaped`，该函数是 private，
     * 故此处不复用其符号），预览侧不再自带正则副本（R101 P2-8）：原先这里的
     * `[A-Za-z0-9_-]{3,64}` 不要求含字母，会把 `A(2024)` / `B(2024)` 这种按年份建的目录
     * 解成同一个键 `2024`，两人的动态被并成一张卡片。
     */
    fun accountKeyOf(userDir: String): String = MomentsLogic.wxidFromDirName(userDir) ?: userDir

    /** 扫描导出根目录；目录不存在/不可读返回 exists=false，不抛异常 */
    fun scan(rootPath: String): ScanResult {
        val root = File(rootPath)
        if (!root.isDirectory) return ScanResult(rootPath, false, emptyList(), 0, 0, 0, 0)
        val moments = ArrayList<Moment>()
        var txtCount = 0
        var skipped = 0
        var imageCount = 0
        var videoCount = 0
        val users = root.listFiles().orEmpty().filter { it.isDirectory }.sortedByDescending { it.name }
        for (u in users) {
            // 每个目录算一次即可（同一目录里成百上千条动态，不必逐条重算）
            val accountKey = accountKeyOf(u.name)
            val days = u.listFiles().orEmpty().filter { it.isDirectory }.sortedByDescending { it.name }
            for (d in days) {
                val files = d.listFiles().orEmpty().filter { it.isFile }
                // 图片/视频按扩展名先分两桶，再按 <prefix><id>_<seq> 前缀归属到具体 snsId
                val imgFiles = files.filter { extOf(it.name) in IMAGE_EXTS }
                val vidFiles = files.filter { extOf(it.name) in VIDEO_EXTS }
                for (f in files) {
                    if (!f.name.endsWith(MomentsLogic.TEXT_EXT)) continue
                    val id = MomentsLogic.parseExportedId(f.name)
                    if (id == null) {
                        skipped++
                        continue
                    }
                    txtCount++
                    val imgs = matchMedia(imgFiles, "img_${id}_")
                    val vids = matchMedia(vidFiles, "vid_${id}_")
                    imageCount += imgs.size
                    videoCount += vids.size
                    moments += Moment(
                        snsId = id,
                        userDir = u.name,
                        dayDir = d.name,
                        accountKey = accountKey,
                        text = bodyOf(readText(f)),
                        images = imgs,
                        videos = vids,
                    )
                }
            }
        }
        return ScanResult(rootPath, true, moments, txtCount, skipped, imageCount, videoCount)
    }

    /**
     * 按 `<prefix>` 归属媒体文件。
     *
     * ⛔ 必须先判前缀再 substring：目录里可能有比 `img_<id>_` 更短的图片名（如 `a.jpg`），
     * 先截取会抛 StringIndexOutOfBoundsException 直接崩。
     * ⛔ 序号必须非空且全数字：`all{isDigit()}` 对空串恒真，`img_1_.jpg` 会被误判成一张图。
     */
    private fun matchMedia(files: List<File>, prefix: String): List<File> =
        files.filter { f ->
            if (!f.name.startsWith(prefix)) return@filter false
            val seq = f.name.substring(prefix.length).substringBefore('.')
            seq.isNotEmpty() && seq.all { it.isDigit() }
        }.sortedBy { it.name }

    /**
     * 成员外层、时间内层聚合；成员按最新动态倒序，组内按日期倒序。
     *
     * ⛔ 分组键是 [Moment.accountKey] 而不是 [Moment.userDir]：好友改昵称后磁盘上会同时存在
     * `张三(wxid_a)` 和 `张三改名(wxid_a)`，按目录名分组会把同一个人显示成两行（用户看着像重复/丢数据）。
     * 目录名只在组里挑一条做展示（最新那条），`UserGroup.userDir` 的语义见其注释。
     */
    fun groupByUser(moments: List<Moment>): List<UserGroup> {
        val groups = moments.groupBy { it.accountKey }
            .map { (_, list) ->
                // 第三个排序键只是为了完全确定（同一天同一 snsId 的两个目录不会随输入顺序抖动）
                val sorted = list.sortedWith(
                    compareByDescending<Moment> { it.dayDir }
                        .thenByDescending { it.snsId }
                        .thenBy { it.userDir }
                )
                val head = sorted.first()
                UserGroup(head.userDir, head.displayUser, sorted)
            }
        // 同昵称不同 wxid：两个「张三」并排列出来会被当成同一个人（与「按成员分组」的本意相反），
        // 只有真撞名时才退回带 wxid 的写法，正常情况下仍然是干净昵称。
        // （按 accountKey 分组后，同一个人只会有一个组 ⇒ 这里计数不会把改名目录算成撞名。）
        val clash = groups.groupingBy { it.displayUser }.eachCount()
        return groups
            .map { g ->
                if ((clash[g.displayUser] ?: 0) > 1 && g.userDir != g.displayUser) {
                    g.copy(displayUser = g.userDir)
                } else g
            }
            .sortedWith(compareByDescending<UserGroup> { it.latestDay }.thenBy { it.displayUser })
    }

    /**
     * 把**同一个成员（同一个 [Moment.accountKey]）**的动态切成日期文件夹，日期倒序（最新在前），
     * 同目录内 snsId 倒序。
     *
     * ⚠️ 入参必须是单个 accountKey 的 moments（[UserGroup.moments]）。传混了多个成员的列表也能跑，
     * 但会把不同人同一天同一个 `dayDir` 合并成一个文件夹 —— 那是错的，调用方别这么传。
     *
     * 顺带的好处：同一好友改名前后两个目录里若有**同名** `dayDir`，在这里天然并成一个日期文件夹，
     * 点进去看到的是这两天合并后的全部动态。这是期望行为，不要为此加「按目录拆分」。
     *
     * `dayDir` 形如 `2026-10-24-2212`，定长且高位在前 ⇒ 字典序倒排 == 时间倒序，
     * 不解析日期（解析错了反而更难查）。
     */
    fun dayGroups(moments: List<Moment>): List<DayFolder> =
        moments.groupBy { it.dayDir }
            .map { (day, list) -> DayFolder(day, list.sortedByDescending { it.snsId }) }
            .sortedByDescending { it.dayDir }

    /** 媒体计数的统一措辞（列表摘要 / 文件夹副标题共用，避免两处写法漂移） */
    fun mediaText(images: Int, videos: Int): String = when {
        images == 0 && videos == 0 -> "无图"
        videos == 0 -> "$images 张图"
        images == 0 -> "$videos 个视频"
        else -> "$images 张图 · $videos 个视频"
    }

    /**
     * 成员文件夹的副标题。
     *
     * ⚠️ [Rows.link] 的副标题是**单行 + 尾部省略**（13sp），一屏约 22~26 个汉字。
     * 这里刻意压短：日期只留 `MM-dd HH:mm`（年份在同名日期文件夹页里能看到），
     * 写全 `2026-10-24 22:12` 会把「N 天 · N 条」挤掉，用户最想先看的是这两个数。
     */
    fun userFolderSubtitle(g: UserGroup): String {
        val parts = ArrayList<String>(4)
        parts += "${g.dayCount} 天"
        parts += "${g.moments.size} 条"
        if (g.videoCount > 0) parts += "${g.videoCount} 视频"
        val latest = shortDay(g.latestDay)
        if (latest.isNotEmpty()) parts += latest
        return parts.joinToString(" · ")
    }

    /** 日期文件夹的副标题：条数 + 图文计数 */
    fun dayFolderSubtitle(d: DayFolder): String =
        "${d.count} 条动态 · ${mediaText(d.imageCount, d.videoCount)}"

    /** `2026-10-24-2212` → `10-24 22:12`（去掉年份，只给副标题省宽度）；非法格式原样返回 */
    fun shortDay(dayDir: String): String {
        val full = prettyDay(dayDir)
        // prettyDay 认不出来就原样返回，此时不猜、不截，免得把 `2026-10-24` 切成 `-10-24`。
        // full[10]==' ' 是「确实是 yyyy-MM-dd HH:mm」的形状校验：只有 4/7 两位是 '-' 时，
        // `2026-10-24-abcdx`（长度也 16）会被误切。
        return if (full.length == 16 && full[4] == '-' && full[7] == '-' && full[10] == ' ') {
            full.substring(5)
        } else full
    }

    /** `2026-10-24-2212` → `2026-10-24 22:12`；格式不符原样返回（不猜、不乱切） */
    fun prettyDay(dayDir: String): String {
        if (dayDir.length != 15 || dayDir[10] != '-') return dayDir
        val date = dayDir.substring(0, 10)
        val hm = dayDir.substring(11)
        if (hm.length != 4 || !hm.all { it.isDigit() }) return dayDir
        return "$date ${hm.substring(0, 2)}:${hm.substring(2)}"
    }

    /** 列表行标题（日期与昵称都在上层文件夹标题上，行内只留正文首句） */
    fun lineTitleOf(m: Moment): String {
        val head = m.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return head.ifBlank { "（这条动态没有文字）" }
    }

    /** 详情弹窗标题：成员 · 日期时间 */
    fun detailTitle(m: Moment): String = "${m.displayUser} · ${prettyDay(m.dayDir)}"

    /** 兼容旧调用：成员 · 日期目录 · 正文首句（不用于分组后的列表行） */
    fun titleOf(m: Moment): String {
        val head = m.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return "${m.displayUser} · ${m.dayDir}" + if (head.isEmpty()) "" else " · $head"
    }

    /** 列表副标题：媒体计数 + 正文摘要 */
    fun summaryOf(m: Moment): String {
        val counts = mediaText(m.images.size, m.videos.size)
        val body = m.text.replace(Regex("\\s+"), " ").trim()
        // 纯图片/视频动态的「正文」段真实内容是一条 CDN URL（导出侧原样保留），
        // 直接摊出来是一长串 qpic.cn 链接，对用户零信息量 ⇒ 有媒体时不再当摘要显示。
        val brief = when {
            body.isEmpty() -> ""
            looksLikeUrlOnly(body) && (m.images.isNotEmpty() || m.videos.isNotEmpty()) -> ""
            body.length <= 60 -> body
            else -> body.substring(0, 60) + "…"
        }
        return if (brief.isEmpty()) counts else "$counts · $brief"
    }

    /**
     * 整段正文只是一个链接（没有空格的自然语言）⇒ 不是给人看的文字。
     *
     * ⚠️ 委托 [MomentsLogic.looksLikeUrlOnly]：导出侧拿它决定 txt 里写不写正文、
     * 预览侧拿它决定摘要显不显示链接 —— 必须是同一个判据。两处各写一遍必然漂移
     * （改了一处忘另一处 ⇒ 导出把正文吃掉了，预览还照样摊一串 qpic.cn）。
     */
    fun looksLikeUrlOnly(body: String): Boolean = MomentsLogic.looksLikeUrlOnly(body)

    /**
     * 三级列表行的副标题。
     *
     * ⛔ 不能再复用 [summaryOf]：那一版是「计数 + 正文前 60 字」，而三级页的**行标题就是正文首句**，
     * 一句话在同一行里出现两遍（标题 + 副标题），看起来像渲染出错。
     * 这里只在正文还有**后续行**时才补充摘要；单行正文就只给媒体计数。
     */
    fun lineSummary(m: Moment): String {
        val counts = mediaText(m.images.size, m.videos.size)
        val rest = m.text.lineSequence()
            .drop(1)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (rest.isEmpty()) return counts
        // 纯图/视频动态的「正文」是一条 CDN URL，摊出来对用户零信息量（同 summaryOf 的理由）
        if (looksLikeUrlOnly(rest) && (m.images.isNotEmpty() || m.videos.isNotEmpty())) return counts
        val brief = if (rest.length <= 50) rest else rest.substring(0, 50) + "…"
        return "$counts · $brief"
    }

    private const val BODY_MARK = "---- 正文 ----"

    /**
     * 从导出的 txt 里剥出**正文**。
     *
     * ⛔ 导出格式（[MomentsLogic.renderText]）前 5 行是固定头：
     *   `snsId=… / 作者=… / 时间=… / 类型=… 来源=… / ---- 正文 ----`
     * 直接取首行会让列表每行都显示 `snsId=-34…`，正文完全不可见 —— 这是本功能的核价值，
     * 必须剥头。没有正文标记时（人工放进来的纯文本）退回全文，不丢内容。
     */
    fun bodyOf(raw: String): String {
        val i = raw.indexOf(BODY_MARK)
        if (i < 0) return raw.trim()
        val rest = raw.substring(i + BODY_MARK.length)
        val media = rest.indexOf("---- 媒体 ----")
        val body = (if (media >= 0) rest.substring(0, media) else rest).trim()
        // 导出侧对「纯图/纯视频 + 正文就是一个链接」写的是占位符（[MomentsLogic.NO_BODY_TEXT]），
        // 那不是用户写的字 ⇒ 当空处理，列表才会落到「（这条动态没有文字）」而不是多显示一行 "(无文字)"。
        return if (body == MomentsLogic.NO_BODY_TEXT) "" else body
    }

    private fun extOf(name: String): String =
        name.substringAfterLast('.', "").lowercase()

    private fun readText(f: File): String = runCatching {
        f.inputStream().use { ins ->
            // ⛔ 不能只 read(buf) 一次：FileInputStream.read(byte[]) 不保证读满，
            // 大文件/慢存储会只返回部分字节，正文被静默截断且没有任何报错。
            val buf = ByteArray(MAX_TEXT_BYTES)
            var off = 0
            while (off < buf.size) {
                val n = ins.read(buf, off, buf.size - off)
                if (n <= 0) break
                off += n
            }
            if (off == 0) "" else String(buf, 0, off, Charsets.UTF_8)
        }
    }.getOrDefault("")
}

/**
 * 建一个纯列表页。
 *
 * 抽出来的唯一原因：三级页面都要挂 [ListView]，而行 View 的 LayoutParams 必须在这里统一换掉。
 * ⛔ [Rows.link] 自带 `LinearLayout.LayoutParams`，而 `AbsListView.setupChild` 会
 * **无条件强转** `AbsListView.LayoutParams` ⇒ 每漏一处真机必 ClassCastException 闪退。
 * 放在一处写死，加页面时就不可能忘。
 *
 * ⚠️ 不复用 convertView：每行都是现建的小 View，本模块列表最大也就几百条，
 * 复用要额外维护「行类型 → 绑定函数」映射，收益不抵成本。
 */
private fun <T : Any> rowsList(ctx: Context, rows: List<T>, bind: (T) -> View): ListView {
    val list = UiKit.listView(ctx, 0.52f)
    list.adapter = object : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = bind(rows[position])
            v.layoutParams = AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            // ⛔ 手势拦截必须挂在**行**上，不能挂在 ListView 上（R98 复验实测推翻第一版写法）。
            //
            // 本页每行都是 Rows.link ⇒ 行根 View 自己 setOnClickListener 过，**它就是触摸目标**。
            // AOSP `ViewGroup.dispatchTouchEvent` 只有在 `mFirstTouchTarget == null`（没有子 View 消费）
            // 时才会把事件派给容器自己，而 `OnTouchListener` 只在 `View.dispatchTouchEvent` 里被调用 ⇒
            // 挂在 ListView 上的 `setOnTouchListener` 对「手指落在行上」一次都不会执行，
            // 外层 Panel 的 ScrollView 照样在超过 touchSlop 时抢走竖向滑动，列表只挪自己那点余量。
            // （PickerPage / GroupManagerPage 的行根不可点、ListView 才是触摸目标，所以那边挂 ListView 有效；
            //   本页照抄会得到一个永不被回调的死监听器。）
            //
            // 返回 false ⇒ 不消费事件，行自己的 onTouchEvent/performClick 照常派发，点击不受影响。
            v.setOnTouchListener { vv, _ ->
                vv.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
            return v
        }
    }
    return list
}

/**
 * 一条动态的详情 UI：缩略图 → 大图 → 视频播放。
 *
 * 三级页面里只有最后一级会用到，但详情弹窗、播放器互斥状态都是重资源，
 * 不能随页面重建而丢（否则连点两个视频会有两段音轨同时出声）⇒ 放 object 里做单例持有。
 */
internal object MomentsPreviewUi {

    /** 当前正在播放的弹窗。同一时刻只允许一个 MediaPlayer 出声，否则两段音轨叠在一起 */
    private var playingDialog: AlertDialog? = null

    /**
     * 关掉正在播放的弹窗。
     * ⛔ **先置空再 dismiss**：dismiss 在窗口已 detach / Activity 已销毁时会抛
     * `IllegalArgumentException`，若先 dismiss 后置空，异常一旦抛出（哪怕被 runCatching 吞掉）
     * 这个静态字段就永久持有已销毁 Activity 的 Dialog（R101 P2-5）。
     */
    private fun closePlaying() {
        val d = playingDialog ?: return
        playingDialog = null
        runCatching { d.dismiss() }
    }

    /** 面板整体关闭时释放播放器；用 val 持有同一实例，Panel.addCloseHook 靠 `===` 去重 */
    private val panelCloseHook: () -> Unit = { closePlaying() }

    fun showDetail(ctx: Context, m: MomentsExportBrowser.Moment) {
        closePlaying()
        val pad = UiKit.dp(ctx, 16)
        val box = ScrollView(ctx).apply { setPadding(pad, pad, pad, pad) }
        val inner = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val text = UiKit.label(ctx, m.text.ifBlank { "（这条动态没有文字）" }, 14f)
        text.setTextColor(UiKit.fgColor(ctx))
        inner.addView(text)

        for (img in m.images) {
            val bmp = runCatching { decodeThumb(img, 480) }.getOrNull()
            if (bmp == null) {
                inner.addView(UiKit.label(ctx, "图片无法预览：${img.name}", 12f, gray = true))
                continue
            }
            inner.addView(
                ImageView(ctx).apply {
                    setImageBitmap(bmp)
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = UiKit.dp(ctx, 8) }
                    contentDescription = img.name
                    // 详情里的是缩略图（480px 抽样解码）；点一下看大图，避免「看不清」
                    setOnClickListener { showBigImage(ctx, img) }
                }
            )
        }

        for ((i, f) in m.videos.withIndex()) {
            inner.addView(
                Rows.link(
                    ctx,
                    "▶ 播放视频 ${i + 1} · ${sizeText(f)}",
                    f.name,
                ) { playVideo(ctx, f) }
            )
        }

        box.addView(inner)
        val dlg = AlertDialog.Builder(ctx)
            .setTitle(MomentsExportBrowser.detailTitle(m))
            .setView(box)
            .setPositiveButton("关闭", null)
            .create()
        dlg.show()
        UiKit.widen(dlg, ctx)
        LogX.i("MOMENTSPREVIEW detail sid=${m.snsId} imgs=${m.images.size} vids=${m.videos.size}")
    }

    /** 点缩略图看大图：解码上限放大到 1600px，仍走 inSampleSize 防 OOM */
    fun showBigImage(ctx: Context, f: File) {
        val bmp = runCatching { decodeThumb(f, 1600) }.getOrNull()
        if (bmp == null) {
            UiKit.toast(ctx, "这张图无法解码：${f.name}")
            return
        }
        val iv = ImageView(ctx).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val dlg = AlertDialog.Builder(ctx)
            .setView(iv)
            .setPositiveButton("关闭", null)
            .create()
        dlg.show()
        UiKit.widen(dlg, ctx)
    }

    /**
     * 内嵌播放已导出的 mp4。
     *
     * ⛔ 不用 `ACTION_VIEW` 起外部播放器：`file://` Uri 在 targetSdk≥24 会触发
     * FileUriExposedException，绕它得配 FileProvider。`VideoView.setVideoPath(path)`
     * 直接按文件路径读，不经过 Uri 暴露检查，最省事也最稳。
     */
    fun playVideo(ctx: Context, f: File) {
        // 面板整体关闭时要释放播放器（Dialog 不属于 Panel）；先注册钩子再关旧的
        Panel.addCloseHook(panelCloseHook)
        // 再点别的视频：先把上一个关掉（它的 dismiss 里会 stopPlayback 释放）
        closePlaying()
        val vv = VideoView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UiKit.dp(ctx, 220),
            )
        }
        val container = FrameLayout(ctx).apply { addView(vv) }
        val dlg = AlertDialog.Builder(ctx)
            .setTitle(f.name)
            .setView(container)
            .setPositiveButton("关闭", null)
            .create()

        // 播放器必须在 dialog 已 attach 后再 start，否则 Surface 还没建好
        dlg.setOnShowListener {
            runCatching {
                vv.setMediaController(MediaController(ctx).apply { setAnchorView(vv) })
                vv.setOnPreparedListener { mp ->
                    mp.isLooping = false
                    vv.start()
                }
                vv.setOnErrorListener { _, what, extra ->
                    LogX.w("MOMENTSPREVIEW video error what=$what extra=$extra file=${f.name}")
                    UiKit.toast(ctx, "这个视频无法播放")
                    true // 已处理，别让系统再弹一个「无法播放」框
                }
                // ⛔ 用 Uri.fromFile 而不是 setVideoPath(path)：后者内部走 Uri.parse，
                // 路径里出现 '#' 会被当成 fragment 起点截断 ⇒ 昵称带 # 的好友视频必然「无法播放」。
                vv.setVideoURI(Uri.fromFile(f))
            }.onFailure {
                UiKit.toast(ctx, "无法播放：${it.javaClass.simpleName}")
            }
        }
        // ⛔ 播放器是重资源，dismiss 必须停并释放，否则退出去还在后台解码
        // （点关闭 / 点外部 / 返回键 都会走到这里）
        dlg.setOnDismissListener {
            runCatching { vv.stopPlayback() }
            if (playingDialog === dlg) playingDialog = null
        }
        dlg.show()
        playingDialog = dlg
        UiKit.widen(dlg, ctx)
        LogX.i("MOMENTSPREVIEW play file=${f.name} size=${f.length()}")
    }

    fun sizeText(f: File): String {
        val n = runCatching { f.length() }.getOrDefault(0L)
        return when {
            n >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", n / 1048576.0)
            n >= 1024 -> "${n / 1024} KB"
            else -> "$n B"
        }
    }

    /** 按 inSampleSize 缩略解码，避免把 1~1.5MB 大图整张读进内存 */
    fun decodeThumb(file: File, maxPx: Int): Bitmap? {
        val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opt)
        if (opt.outWidth <= 0 || opt.outHeight <= 0) return null
        var sample = 1
        while (opt.outWidth / sample > maxPx || opt.outHeight / sample > maxPx) sample *= 2
        return BitmapFactory.decodeFile(
            file.path,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }
}

/**
 * 连点防抖。
 *
 * `Panel.push` 没有「同一页去了就不再加一层」的判断，连点两下就压两层同样的页面，返回要按两次。
 * 列表行是最容易连点的位置（尤其点完没立刻出页面时用户会再点一次）。
 *
 * ⚠️ 不能用「已跳转过」的布尔量：页面实例活在 Panel 栈里，从下级返回后它不会复位，
 * 再点就永远没反应了。按时间窗判就没有这个复位问题。
 */
private class NavGate {
    private var lastAt = 0L

    fun allow(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastAt < 600L) return false
        lastAt = now
        return true
    }
}

/**
 * 第一级：成员文件夹列表。从朋友圈设置页「预览已导出内容」push 进来。
 *
 * 每个成员行就是一个文件夹，点进去是该成员的日期文件夹（[MomentsDayFoldersPage]）。
 */
class MomentsExportPreviewPage(
    private val overridePath: String? = null,
) : PanelPage {

    override val title = "已导出预览"

    private val navGate = NavGate()

    /**
     * 扫描结果缓存（按路径比对）。
     *
     * 页面对象活在 Panel 栈里：从日期文件夹页退回来时 `render()` 会重建 View、再走一遍 build()，
     * 不缓存就会每次返回都在主线程 `listFiles` 重扫整个导出目录 —— 上千条动态时会卡一下。
     * 只读预览，导出期间新增的内容靠「退出重进」看到，这个取舍可以接受。
     */
    private var cachedPath: String? = null
    private var cached: MomentsExportBrowser.ScanResult? = null

    override fun build(ctx: Context): View {
        val path = overridePath?.takeIf { it.isNotBlank() }
            ?: com.lx.wxgroup.data.Kv.getString(com.lx.wxgroup.data.Keys.MOMENTS_EXPORT_PATH)
        val result = cached?.takeIf { cachedPath == path }
            ?: MomentsExportBrowser.scan(path).also { cachedPath = path; cached = it }
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        root.addView(Rows.note(ctx, "导出目录：$path"))
        if (!result.exists) {
            root.addView(Rows.note(ctx, "目录不存在或不可读，先导出一次或改一下路径。"))
            return root
        }
        if (result.moments.isEmpty()) {
            root.addView(
                Rows.note(
                    ctx,
                    "还没扫到已导出的动态。" +
                        if (result.skipped > 0) "（跳过 ${result.skipped} 个无法识别的 txt）" else "",
                )
            )
            root.addView(Rows.note(ctx, "目录结构应为：昵称(wxid)/yyyy-MM-dd-HHmm/<动态>.txt + 图片 + 视频"))
            return root
        }

        val groups = MomentsExportBrowser.groupByUser(result.moments)
        root.addView(
            Rows.note(
                ctx,
                "${groups.size} 位好友 · ${result.moments.size} 条动态 · " +
                    MomentsExportBrowser.mediaText(result.imageCount, result.videoCount) +
                    if (result.skipped > 0) " · 跳过 ${result.skipped} 个 txt" else "",
            )
        )

        root.addView(
            rowsList(ctx, groups) { g ->
                Rows.link(
                    ctx,
                    "📁 ${g.displayUser}",
                    MomentsExportBrowser.userFolderSubtitle(g),
                ) {
                    if (navGate.allow()) Panel.push(MomentsDayFoldersPage(g))
                }
            }
        )
        root.addView(
            Rows.note(
                ctx,
                "本页是打开时的快照：导出中新加的内容要退出重进才可见。" +
                    "只读，不改、不删导出文件。",
            )
        )
        // dirs 是磁盘上的原始目录数：好友改过昵称时它会大于 users（3 个目录合成 1 个成员），
        // 真机核对「改名目录有没有被并掉」直接看这两个数即可。
        LogX.i(
            "MOMENTSPREVIEW lv1 users=${groups.size} " +
                "dirs=${result.moments.map { it.userDir }.distinct().size} moments=${result.moments.size}"
        )
        return root
    }
}

/** 第二级：某成员的日期文件夹列表（磁盘上真实存在的那一级目录） */
class MomentsDayFoldersPage(
    private val group: MomentsExportBrowser.UserGroup,
) : PanelPage {

    override val title: String get() = "📁 ${group.displayUser}"

    private val navGate = NavGate()

    override fun build(ctx: Context): View {
        val days = MomentsExportBrowser.dayGroups(group.moments)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        if (days.isEmpty()) {
            // group 来自 groupByUser，正常不可能为空；真到了这步说明数据在内存里被改过，
            // 给一句能看懂的话，而不是白屏（也不先报「0 个文件夹」再说一遍，那两句是重复的）
            root.addView(Rows.note(ctx, "${group.displayUser} 下没有可显示的日期文件夹。"))
            return root
        }
        root.addView(
            Rows.note(
                ctx,
                "${days.size} 个日期文件夹 · ${group.moments.size} 条动态 · " +
                    MomentsExportBrowser.mediaText(group.imageCount, group.videoCount),
            )
        )

        root.addView(
            rowsList(ctx, days) { d ->
                Rows.link(
                    ctx,
                    "📁 ${MomentsExportBrowser.prettyDay(d.dayDir)}",
                    MomentsExportBrowser.dayFolderSubtitle(d),
                ) {
                    if (navGate.allow()) Panel.push(MomentsDayMomentsPage(group, d))
                }
            }
        )
        root.addView(Rows.note(ctx, "文件夹名就是导出时的目录名（导出时间），按时间倒序。"))
        LogX.i("MOMENTSPREVIEW lv2 user=${group.userDir} days=${days.size}")
        return root
    }
}

/** 第三级：某个日期文件夹里的动态列表，点一条看详情（大图 / 播放视频） */
class MomentsDayMomentsPage(
    private val group: MomentsExportBrowser.UserGroup,
    private val day: MomentsExportBrowser.DayFolder,
) : PanelPage {

    override val title: String get() = MomentsExportBrowser.prettyDay(day.dayDir)

    private val navGate = NavGate()

    override fun build(ctx: Context): View {
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(
            Rows.note(
                ctx,
                "${group.displayUser} · ${day.count} 条动态 · " +
                    MomentsExportBrowser.mediaText(day.imageCount, day.videoCount),
            )
        )
        root.addView(
            rowsList(ctx, day.moments) { m ->
                Rows.link(
                    ctx,
                    MomentsExportBrowser.lineTitleOf(m),
                    // ⛔ 用 lineSummary 不用 summaryOf：行标题已经是正文首句，
                    // summaryOf 会把同一句话再当摘要显示一遍
                    MomentsExportBrowser.lineSummary(m),
                ) {
                    if (navGate.allow()) MomentsPreviewUi.showDetail(ctx, m)
                }
            }
        )
        LogX.i("MOMENTSPREVIEW lv3 day=${day.dayDir} count=${day.count}")
        return root
    }
}
