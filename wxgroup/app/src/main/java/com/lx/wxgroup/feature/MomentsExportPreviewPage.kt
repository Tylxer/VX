package com.lx.wxgroup.feature

import android.app.AlertDialog
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.VideoView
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
 * - [MomentsExportPreviewPage] 只负责画 UI + 解码缩略图 + 播放视频。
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
        val userDir: String,
        val displayUser: String,
        /** 已按 dayDir 倒序（同一天内按 snsId 倒序）排列 */
        val moments: List<Moment>,
    ) {
        val dayCount: Int get() = moments.map { it.dayDir }.distinct().size
        val latestDay: String get() = moments.firstOrNull()?.dayDir.orEmpty()
        val videoCount: Int get() = moments.sumOf { it.videos.size }
    }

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
                    moments += Moment(id, u.name, d.name, bodyOf(readText(f)), imgs, vids)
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

    /** 成员外层、时间内层聚合；成员按最新动态倒序，组内按日期倒序 */
    fun groupByUser(moments: List<Moment>): List<UserGroup> {
        val groups = moments.groupBy { it.userDir }
            .map { (dir, list) ->
                val sorted = list.sortedWith(
                    compareByDescending<Moment> { it.dayDir }.thenByDescending { it.snsId }
                )
                UserGroup(dir, sorted.first().displayUser, sorted)
            }
        // 同昵称不同 wxid：两个「张三」并排列出来会被当成同一个人（与「按成员分组」的本意相反），
        // 只有真撞名时才退回带 wxid 的写法，正常情况下仍然是干净昵称。
        val clash = groups.groupingBy { it.displayUser }.eachCount()
        return groups
            .map { g ->
                if ((clash[g.displayUser] ?: 0) > 1 && g.userDir != g.displayUser) {
                    g.copy(displayUser = g.userDir)
                } else g
            }
            .sortedWith(compareByDescending<UserGroup> { it.latestDay }.thenBy { it.displayUser })
    }

    /** `2026-10-24-2212` → `2026-10-24 22:12`；格式不符原样返回（不猜、不乱切） */
    fun prettyDay(dayDir: String): String {
        if (dayDir.length != 15 || dayDir[10] != '-') return dayDir
        val date = dayDir.substring(0, 10)
        val hm = dayDir.substring(11)
        if (hm.length != 4 || !hm.all { it.isDigit() }) return dayDir
        return "$date ${hm.substring(0, 2)}:${hm.substring(2)}"
    }

    /** 列表行标题（已按成员/时间分组，昵称与日期都在分组标题上，行内只留正文首句） */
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
        val counts = when {
            m.images.isEmpty() && m.videos.isEmpty() -> "无图"
            m.images.isEmpty() -> "${m.videos.size} 个视频"
            m.videos.isEmpty() -> "${m.images.size} 张图"
            else -> "${m.images.size} 张图 · ${m.videos.size} 个视频"
        }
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

    /** 整段正文只是一个链接（没有空格的自然语言）⇒ 不是给人看的文字 */
    fun looksLikeUrlOnly(body: String): Boolean =
        body.contains("://") && !body.contains(' ') && !body.contains('\n')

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
        return (if (media >= 0) rest.substring(0, media) else rest).trim()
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

/** 已导出内容预览页：从 Panel 栈 push 进来，返回回到朋友圈设置页 */
class MomentsExportPreviewPage(
    private val overridePath: String? = null,
) : PanelPage {

    override val title = "已导出预览"

    /** 当前正在播放的弹窗。同一时刻只允许一个 MediaPlayer 出声，否则两段音轨叠在一起 */
    private var playingDialog: AlertDialog? = null

    /** 扁平化后的列表行：成员标题 / 日期小节 / 动态条目 */
    private sealed class RowItem {
        data class Member(val group: MomentsExportBrowser.UserGroup) : RowItem()
        data class Day(val dayDir: String, val count: Int) : RowItem()
        data class Item(val m: MomentsExportBrowser.Moment) : RowItem()
    }

    override fun build(ctx: Context): View {
        val path = overridePath?.takeIf { it.isNotBlank() }
            ?: com.lx.wxgroup.data.Kv.getString(com.lx.wxgroup.data.Keys.MOMENTS_EXPORT_PATH)
        val result = MomentsExportBrowser.scan(path)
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
                "${result.moments.size} 条动态 · ${groups.size} 位好友 · " +
                    "${result.imageCount} 张图 · ${result.videoCount} 个视频" +
                    if (result.skipped > 0) " · 跳过 ${result.skipped} 个 txt" else "",
            )
        )

        // 折叠状态：按 userDir 记；点成员标题切换后重建行列表
        val collapsed = HashSet<String>()
        val rows = ArrayList<RowItem>()

        fun rebuild() {
            rows.clear()
            for (g in groups) {
                rows.add(RowItem.Member(g))
                if (g.userDir in collapsed) continue
                var i = 0
                while (i < g.moments.size) {
                    val day = g.moments[i].dayDir
                    var j = i
                    while (j < g.moments.size && g.moments[j].dayDir == day) j++
                    rows.add(RowItem.Day(day, j - i))
                    for (k in i until j) rows.add(RowItem.Item(g.moments[k]))
                    i = j
                }
            }
        }
        rebuild()

        val list = UiKit.listView(ctx, 0.52f)
        list.adapter = object : BaseAdapter() {
            override fun getCount(): Int = rows.size
            override fun getItem(position: Int): Any = rows[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getViewTypeCount(): Int = 3
            override fun getItemViewType(position: Int): Int = when (rows[position]) {
                is RowItem.Member -> 0
                is RowItem.Day -> 1
                is RowItem.Item -> 2
            }

            // 日期小节是纯标题，点了不该有选中反馈
            override fun isEnabled(position: Int): Boolean = rows[position] !is RowItem.Day

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val v = when (val r = rows[position]) {
                    is RowItem.Member -> {
                        val g = r.group
                        val mark = if (g.userDir in collapsed) "▸" else "▾"
                        val sub = "${g.dayCount} 天 · ${g.moments.size} 条 · 最新 " +
                            MomentsExportBrowser.prettyDay(g.latestDay) +
                            if (g.videoCount > 0) " · ${g.videoCount} 个视频" else ""
                        Rows.link(ctx, "$mark ${g.displayUser}", sub) {
                            if (!collapsed.remove(g.userDir)) collapsed.add(g.userDir)
                            rebuild()
                            notifyDataSetChanged()
                        }
                    }
                    is RowItem.Day -> Rows.section(
                        ctx,
                        "  ${MomentsExportBrowser.prettyDay(r.dayDir)} · ${r.count} 条",
                    )
                    is RowItem.Item -> Rows.link(
                        ctx,
                        MomentsExportBrowser.lineTitleOf(r.m),
                        MomentsExportBrowser.summaryOf(r.m),
                    ) { showDetail(ctx, r.m) }
                }
                // ⛔ Rows.link 自带 LinearLayout.LayoutParams，而 AbsListView.setupChild 会
                // **无条件强转** AbsListView.LayoutParams ⇒ 不换掉真机必 ClassCastException 闪退。
                v.layoutParams = AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                return v
            }
        }
        root.addView(list)
        return root
    }

    private fun showDetail(ctx: Context, m: MomentsExportBrowser.Moment) {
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
    private fun showBigImage(ctx: Context, f: File) {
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
    private fun playVideo(ctx: Context, f: File) {
        // 再点别的视频：先把上一个关掉（它的 dismiss 里会 stopPlayback 释放）
        playingDialog?.let { runCatching { it.dismiss() } }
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

    private fun sizeText(f: File): String {
        val n = runCatching { f.length() }.getOrDefault(0L)
        return when {
            n >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", n / 1048576.0)
            n >= 1024 -> "${n / 1024} KB"
            else -> "$n B"
        }
    }

    /** 按 inSampleSize 缩略解码，避免把 1~1.5MB 大图整张读进内存 */
    private fun decodeThumb(file: File, maxPx: Int): android.graphics.Bitmap? {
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
