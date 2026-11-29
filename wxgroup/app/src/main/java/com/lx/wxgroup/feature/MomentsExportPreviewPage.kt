package com.lx.wxgroup.feature

import android.app.AlertDialog
import android.content.Context
import android.graphics.BitmapFactory
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lx.wxgroup.ui.PanelPage
import com.lx.wxgroup.ui.Rows
import com.lx.wxgroup.ui.UiKit
import com.lx.wxgroup.util.LogX
import java.io.File

/**
 * 朋友圈「已导出内容」只读预览（需求：朋友圈-路径 增加预览）。
 *
 * 导出的目录结构由 [MomentsLogic.exportDir] 定死：
 *   `<root>/昵称(wxid)/yyyy-MM-dd-HHmm/<snsId>.txt + img_<snsId>_<i>.ext`
 * 本页按这个结构扫描并展示，**全程只读**：不改文件、不删、不重建索引、不碰数据库。
 *
 * 拆两层的原因：
 * - [MomentsExportBrowser] 只吃 `java.io.File`，不 import 任何 Android 类 ⇒ 可 JVM 单测；
 * - [MomentsExportPreviewPage] 只负责画 UI + 解码缩略图。
 */
object MomentsExportBrowser {

    /** 单条动态正文最多读这么多字节，防止一个异常大文件把预览页拖死 */
    const val MAX_TEXT_BYTES = 64 * 1024

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")

    data class Moment(
        val snsId: Long,
        val userDir: String,
        val dayDir: String,
        val text: String,
        val images: List<File>,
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
    )

    /** 扫描导出根目录；目录不存在/不可读返回 exists=false，不抛异常 */
    fun scan(rootPath: String): ScanResult {
        val root = File(rootPath)
        if (!root.isDirectory) return ScanResult(rootPath, false, emptyList(), 0, 0, 0)
        val moments = ArrayList<Moment>()
        var txtCount = 0
        var skipped = 0
        var imageCount = 0
        val users = root.listFiles().orEmpty().filter { it.isDirectory }.sortedByDescending { it.name }
        for (u in users) {
            val days = u.listFiles().orEmpty().filter { it.isDirectory }.sortedByDescending { it.name }
            for (d in days) {
                val files = d.listFiles().orEmpty()
                val allImages = files.filter { it.isFile && extOf(it.name) in IMAGE_EXTS }
                for (f in files) {
                    if (!f.isFile || !f.name.endsWith(MomentsLogic.TEXT_EXT)) continue
                    val id = MomentsLogic.parseExportedId(f.name)
                    if (id == null) {
                        skipped++
                        continue
                    }
                    txtCount++
                    val prefix = "img_${id}_"
                    val imgs = allImages.filter { img ->
                        // ⛔ 必须先判前缀再 substring：目录里可能有比 "img_<id>_" 更短的图片名
                        // （如 a.jpg），先截取会抛 StringIndexOutOfBoundsException 直接崩。
                        if (!img.name.startsWith(prefix)) return@filter false
                        val seq = img.name.substring(prefix.length).substringBefore('.')
                        seq.isNotEmpty() && seq.all { it.isDigit() }
                    }.sortedBy { it.name }
                    imageCount += imgs.size
                    moments += Moment(id, u.name, d.name, bodyOf(readText(f)), imgs)
                }
            }
        }
        return ScanResult(rootPath, true, moments, txtCount, skipped, imageCount)
    }

    /** 列表主标题：昵称 · 目录日期 · 正文首行 */
    fun titleOf(m: Moment): String {
        val head = m.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return "${m.displayUser} · ${m.dayDir}" + if (head.isEmpty()) "" else " · $head"
    }

    /** 列表副标题：图片数 + 正文摘要 */
    fun summaryOf(m: Moment): String {
        val imgs = if (m.images.isEmpty()) "无图" else "${m.images.size} 张图"
        val body = m.text.replace(Regex("\\s+"), " ").trim()
        val brief = if (body.length <= 60) body else body.substring(0, 60) + "…"
        return if (brief.isEmpty()) imgs else "$imgs · $brief"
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
            root.addView(Rows.note(ctx, "目录结构应为：昵称(wxid)/yyyy-MM-dd-HHmm/<动态>.txt + 图片"))
            return root
        }

        root.addView(
            Rows.note(
                ctx,
                "${result.moments.size} 条动态 · ${result.imageCount} 张图" +
                    if (result.skipped > 0) " · 跳过 ${result.skipped} 个 txt" else "",
            )
        )
        val list = UiKit.listView(ctx, 0.48f)
        list.adapter = object : BaseAdapter() {
            override fun getCount(): Int = result.moments.size
            override fun getItem(position: Int): MomentsExportBrowser.Moment = result.moments[position]
            override fun getItemId(position: Int): Long = getItem(position).snsId
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val m = getItem(position)
                val row = Rows.link(ctx, MomentsExportBrowser.titleOf(m), MomentsExportBrowser.summaryOf(m)) {
                    showDetail(ctx, m)
                }
                // ⛔ Rows.link 自带 LinearLayout.LayoutParams，而 AbsListView.setupChild 会
                // **无条件强转** AbsListView.LayoutParams ⇒ 不换掉真机必 ClassCastException 闪退。
                row.layoutParams = AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                return row
            }
        }
        root.addView(list)
        return root
    }

    private fun showDetail(ctx: Context, m: MomentsExportBrowser.Moment) {
        val pad = UiKit.dp(ctx, 16)
        val box = ScrollView(ctx).apply {
            setPadding(pad, pad, pad, pad)
        }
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
                }
            )
        }
        box.addView(inner)
        AlertDialog.Builder(ctx)
            .setTitle("${m.displayUser} · ${m.dayDir}")
            .setView(box)
            .setPositiveButton("关闭", null)
            .show()
        LogX.i("MOMENTSPREVIEW detail sid=${m.snsId} imgs=${m.images.size}")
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
