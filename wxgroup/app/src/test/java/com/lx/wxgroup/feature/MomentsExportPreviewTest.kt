package com.lx.wxgroup.feature

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 朋友圈已导出预览的纯逻辑单测（[MomentsExportBrowser] 只吃 java.io.File，无 Android 依赖）。
 *
 * 每条都用变异视角写：断言指向「如果实现错了，真机会看到什么」，
 * 例如图片前缀匹配少了结尾下划线 ⇒ img_12_0 会被错配到 snsId=1 的动态上。
 */
class MomentsExportPreviewTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun mk(root: File, user: String, day: String, name: String, content: String = "正文"): File {
        val dir = File(File(root, user), day)
        // 同一目录连建多个文件时，mkdirs() 第二次返回 false（已存在），不是失败
        assertTrue("mkdirs $dir", dir.exists() || dir.mkdirs())
        return File(dir, name).apply { writeText(content, Charsets.UTF_8) }
    }

    @Test
    fun scanMissingRootReturnsExistsFalse() {
        val r = MomentsExportBrowser.scan(File(tmp.root, "no-such-dir").path)
        assertFalse(r.exists)
        assertTrue(r.moments.isEmpty())
        assertEquals(0, r.txtCount)
    }

    @Test
    fun scanReadsNestedStructureAndNegativeSnsId() {
        val root = tmp.newFolder("moments")
        mk(root, "张三(wxid_a)", "2026-11-28-2100", "-3447438253133393222.txt", "第一条\n第二行")
        val r = MomentsExportBrowser.scan(root.path)

        assertTrue(r.exists)
        assertEquals(1, r.moments.size)
        assertEquals(1, r.txtCount)
        val m = r.moments[0]
        assertEquals(-3447438253133393222L, m.snsId)
        assertEquals("张三", m.displayUser)
        assertEquals("2026-11-28-2100", m.dayDir)
        assertTrue(m.text.contains("第一条"))
        // title 取正文首行，不把 wxid 摊给用户
        assertTrue(MomentsExportBrowser.titleOf(m).startsWith("张三 · 2026-11-28-2100 · 第一条"))
        assertFalse(MomentsExportBrowser.titleOf(m).contains("wxid"))
    }

    @Test
    fun imagePrefixMustHaveTrailingUnderscore() {
        // snsId=1 的动态，目录里同时有 img_1_0.jpg 和 img_12_0.jpg。
        // 前缀若不带上结尾 '_'，img_12_0 会被错配进来 ⇒ 真机预览会串图。
        val root = tmp.newFolder("moments2")
        mk(root, "u", "2026-11-28-2100", "1.txt")
        mk(root, "u", "2026-11-28-2100", "img_1_0.jpg")
        mk(root, "u", "2026-11-28-2100", "img_12_0.jpg")
        mk(root, "u", "2026-11-28-2100", "img_1_10.png")
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertEquals(2, m.images.size)
        assertTrue(m.images.all { it.name.startsWith("img_1_") })
        assertFalse("img_12_0 绝不能配给 snsId=1", m.images.any { it.name == "img_12_0.jpg" })
        assertTrue(m.images.any { it.name == "img_1_10.png" })
        assertTrue(MomentsExportBrowser.summaryOf(m).startsWith("2 张图"))
    }

    @Test
    fun skipsUnrecognizedTxtWithoutCrashing() {
        val root = tmp.newFolder("moments3")
        mk(root, "u", "2026-11-28-2100", "not-an-id.txt", "脏文件")
        mk(root, "u", "2026-11-28-2100", "abc.txt", "另一个")
        mk(root, "u", "2026-11-28-2100", "999.txt", "合法但无图")
        val r = MomentsExportBrowser.scan(root.path)

        assertEquals(1, r.moments.size)
        assertEquals(999L, r.moments[0].snsId)
        assertTrue(MomentsExportBrowser.summaryOf(r.moments[0]).startsWith("无图"))
    }

    @Test
    fun onlyImageExtensionsCount() {
        val root = tmp.newFolder("moments4")
        mk(root, "u", "2026-11-28-2100", "7.txt")
        mk(root, "u", "2026-11-28-2100", "img_7_0.jpg")
        mk(root, "u", "2026-11-28-2100", "img_7_1.tmp") // .tmp 半成品不算
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.images.size)
        assertEquals("img_7_0.jpg", m.images[0].name)
    }

    @Test
    fun multipleUsersAndDaysAreAllScanned() {
        val root = tmp.newFolder("moments5")
        mk(root, "A(wxid_1)", "2026-11-27-1000", "11.txt")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "12.txt")
        mk(root, "B(wxid_2)", "2026-11-28-1100", "13.txt")
        val r = MomentsExportBrowser.scan(root.path)
        assertEquals(3, r.moments.size)
        assertEquals(3, r.txtCount)
        assertEquals(0, r.skipped)
    }

    @Test
    fun bodyStripsRealExportHeader() {
        // ⛔ P1 主锁：真实 txt 由 MomentsLogic.renderText 生成（复验 P2：fixture 不能手抄，
        // 否则 renderText 改标记文案时本例会全绿而真机复发 P1）。前 5 行是固定头，
        // 正文在 "---- 正文 ----" 之后、媒体段之前。真机表现=每行显示 "snsId=-34…"、正文不可见。
        val root = tmp.newFolder("momentsHdr")
        val sns = -3447438253133393222L
        val body = "今天天气真好，出去走走"
        // 模拟真实 protobuf：正文与 URL 之间是非打印分隔（0x00），extractText 才会切成两段。
        // 媒体段已取消（R100「其他链接也取消」），所以 URL 不会出现在 txt 里；
        // 预览侧 bodyOf 仍保留切媒体段的兼容分支，历史文件（旧版本写的）照样能读。
        val blob = body.toByteArray(Charsets.UTF_8) +
            byteArrayOf(0) +
            "https://shmmsns.qpic.cn/mmsns/abc".toByteArray(Charsets.UTF_8)
        val raw = MomentsLogic.renderText(
            MomentsLogic.Item(
                snsId = sns,
                wxid = "wxid_a",
                nick = "张三",
                createTime = 1_800_000_000L, // 秒级，millisOf 会 ×1000
                type = 1,
                sourceType = 2,
                localFlag = 50,
                content = blob,
            ),
            java.time.ZoneId.of("Asia/Shanghai"),
        )
        mk(root, "张三(wxid_a)", "2026-11-28-2100", "$sns.txt", raw)
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertEquals("正文必须只含 ---- 正文 ---- 之后的内容", body, m.text)
        assertFalse("标题里不能出现内部字段", MomentsExportBrowser.titleOf(m).contains("snsId"))
        assertFalse("摘要里不能出现内部字段", MomentsExportBrowser.summaryOf(m).contains("snsId"))
        assertTrue(MomentsExportBrowser.titleOf(m).endsWith(body))
        assertTrue(MomentsExportBrowser.summaryOf(m).contains(body))
        assertFalse("媒体 URL 不能混进正文", m.text.contains("qpic.cn"))
    }

    @Test
    fun bodyWithoutMarkerFallsBackToWholeText() {
        // 没有 "---- 正文 ----" 标记（人工放进去的纯文本）⇒ 退回全文，不丢内容
        assertEquals("甲乙丙", MomentsExportBrowser.bodyOf("  甲乙丙  \n"))
    }

    @Test
    fun emptyImageSequenceIsRejected() {
        // img_1_.jpg 序号为空：all{isDigit()} 对空串恒真会误判成一张图，必须显式排除
        val root = tmp.newFolder("momentsSeq")
        mk(root, "u", "2026-11-28-2100", "1.txt")
        mk(root, "u", "2026-11-28-2100", "img_1_.jpg")
        mk(root, "u", "2026-11-28-2100", "img_1_0.jpg")
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.images.size)
        assertEquals("img_1_0.jpg", m.images[0].name)
    }

    @Test
    fun nonNumericImageSequenceIsRejected() {
        // 复核建议：序号非数字（img_1_abc.jpg）也必须排除，否则会当成一张解码失败的图
        val root = tmp.newFolder("momentsSeq2")
        mk(root, "u", "2026-11-28-2100", "1.txt")
        mk(root, "u", "2026-11-28-2100", "img_1_abc.jpg")
        mk(root, "u", "2026-11-28-2100", "img_1_0.jpg")
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.images.size)
        assertEquals("img_1_0.jpg", m.images[0].name)
    }

    @Test
    fun shortImageNameDoesNotCrashScan() {
        // 回归：`img.name.substring(prefix.length)` 若在判前缀之前执行，
        // 目录里比 "img_<id>_" 更短的图片名（a.jpg）会抛 StringIndexOutOfBoundsException。
        val root = tmp.newFolder("momentsShort")
        mk(root, "u", "2026-11-28-2100", "123.txt")
        mk(root, "u", "2026-11-28-2100", "a.jpg")     // 长度 5 < "img_123_" 长度 8
        mk(root, "u", "2026-11-28-2100", "img_123_0.jpg")
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.images.size)
        assertEquals("img_123_0.jpg", m.images[0].name)
    }

    @Test
    fun textReadIsCappedForSafety() {
        val root = tmp.newFolder("moments6")
        val huge = "x".repeat(MomentsExportBrowser.MAX_TEXT_BYTES + 5000)
        mk(root, "u", "2026-11-28-2100", "5.txt", huge)
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals("正文最多只读 MAX_TEXT_BYTES 字节", MomentsExportBrowser.MAX_TEXT_BYTES, m.text.length)
        // 复核建议：只比长度的话，`String(buf)` 式尾部补 \u0000 的实现照样绿 ⇒ 必须显式排除
        assertFalse("截断不能补 \\u0000", m.text.contains('\u0000'))
    }

    // ---------------------------------------------------- 视频（R96：vid_<id>_<i>.mp4）

    @Test
    fun videoFilesAreScannedNotIgnored() {
        // ⛔ 回归锁：导出侧落盘名是 vid_<snsId>_<i>.mp4（MomentsLogic.fileNameFor 按扩展名定前缀），
        // 预览原来只匹配 img_ 前缀 ⇒ 视频整条不显示、真机永远播不了。
        val root = tmp.newFolder("mv1")
        mk(root, "u", "2026-11-28-2100", "123.txt")
        mk(root, "u", "2026-11-28-2100", "vid_123_0.mp4")
        mk(root, "u", "2026-11-28-2100", "vid_123_1.mov")
        val r = MomentsExportBrowser.scan(root.path)
        val m = r.moments.single()

        assertEquals(0, m.images.size)
        assertEquals(2, m.videos.size)
        assertEquals(2, r.videoCount)
        assertTrue(MomentsExportBrowser.summaryOf(m).startsWith("2 个视频"))
    }

    @Test
    fun videoPrefixMustHaveTrailingUnderscore() {
        // 与图片同款串号守卫：snsId=1 绝不能把 vid_12_0.mp4 认成自己的
        val root = tmp.newFolder("mv2")
        mk(root, "u", "2026-11-28-2100", "1.txt")
        mk(root, "u", "2026-11-28-2100", "vid_1_0.mp4")
        mk(root, "u", "2026-11-28-2100", "vid_12_0.mp4")
        mk(root, "u", "2026-11-28-2100", "vid_1_.mp4")   // 空序号
        mk(root, "u", "2026-11-28-2100", "vid_1_abc.mp4") // 非数字序号
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertEquals(1, m.videos.size)
        assertEquals("vid_1_0.mp4", m.videos[0].name)
    }

    @Test
    fun imageAndVideoOfSameIdAreSplit() {
        val root = tmp.newFolder("mv3")
        mk(root, "u", "2026-11-28-2100", "7.txt")
        mk(root, "u", "2026-11-28-2100", "img_7_0.jpg")
        mk(root, "u", "2026-11-28-2100", "vid_7_0.mp4")
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertEquals(1, m.images.size)
        assertEquals(1, m.videos.size)
        assertTrue(MomentsExportBrowser.summaryOf(m).startsWith("1 张图 · 1 个视频"))
    }

    @Test
    fun videoExtensionMatchIsCaseInsensitive() {
        // 扩展名大小写不敏感（extOf 做了 lowercase）；导出侧前缀固定小写 vid_
        val root = tmp.newFolder("mv4")
        mk(root, "u", "2026-11-28-2100", "8.txt")
        mk(root, "u", "2026-11-28-2100", "vid_8_0.MP4")
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.videos.size)
    }

    // ---------------------------------------------------- 按成员/时间分组

    @Test
    fun groupByUserPutsMemberOuterAndDayDesc() {
        val root = tmp.newFolder("grp")
        mk(root, "A(wxid_1)", "2026-11-27-1000", "11.txt")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "12.txt")
        mk(root, "B(wxid_2)", "2026-11-28-1100", "13.txt")
        val groups = MomentsExportBrowser.groupByUser(
            MomentsExportBrowser.scan(root.path).moments
        )

        assertEquals("两位成员各一组，不能平铺成 3 行", 2, groups.size)
        // 成员按最新动态倒序：B(11-28-1100) 比 A(11-28-1000) 新
        assertEquals("B(wxid_2)", groups[0].userDir)
        assertEquals("B", groups[0].displayUser)
        assertEquals("A(wxid_1)", groups[1].userDir)
        // 组内日期倒序
        assertEquals(
            listOf("2026-11-28-1000", "2026-11-27-1000"),
            groups[1].moments.map { it.dayDir },
        )
        assertEquals(2, groups[1].dayCount)
        assertEquals("2026-11-28-1000", groups[1].latestDay)
    }

    @Test
    fun sameDisplayNameDifferentWxidAreDisambiguated() {
        // 两个不同好友都叫「张三」：成员标题若都只写「张三」，用户会以为是同一个人 ——
        // 与「按成员分组」的目相反。只有真撞名时才退回带 wxid 的写法。
        val root = tmp.newFolder("clash")
        mk(root, "张三(wxid_a)", "2026-11-28-1000", "1.txt")
        mk(root, "张三(wxid_b)", "2026-11-28-1100", "2.txt")
        mk(root, "李四(wxid_c)", "2026-11-28-1200", "3.txt")
        val groups = MomentsExportBrowser.groupByUser(
            MomentsExportBrowser.scan(root.path).moments
        )

        assertEquals(3, groups.size)
        assertTrue("撞名的必须带 wxid 区分", groups.any { it.displayUser == "张三(wxid_a)" })
        assertTrue("撞名的必须带 wxid 区分", groups.any { it.displayUser == "张三(wxid_b)" })
        assertTrue("不撞名的仍是干净昵称", groups.any { it.displayUser == "李四" })
        assertFalse("不能出现两个一模一样的张三", groups.count { it.displayUser == "张三" } > 1)
    }

    @Test
    fun prettyDayFormatsAndRejectsOddInput() {
        assertEquals("2026-10-24 22:12", MomentsExportBrowser.prettyDay("2026-10-24-2212"))
        // 格式不符原样返回，不猜不乱切
        assertEquals("2026-10-24", MomentsExportBrowser.prettyDay("2026-10-24"))
        assertEquals("2026-10-24-abcd", MomentsExportBrowser.prettyDay("2026-10-24-abcd"))
    }

    @Test
    fun summaryHidesBareUrlForMediaOnlyMoment() {
        // 纯图片/视频动态的正文段真实内容是 CDN URL（真机导出实测），
        // 摊在摘要里是一长串 qpic.cn，对用户零信息量 ⇒ 有媒体时不再当摘要
        val root = tmp.newFolder("urlonly")
        mk(root, "u", "2026-11-28-2100", "9.txt", "2qhttp://shmmsns.qpic.cn/mmsns/abc/1508")
        mk(root, "u", "2026-11-28-2100", "img_9_0.jpg")
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertTrue(MomentsExportBrowser.summaryOf(m).startsWith("1 张图"))
        assertFalse(MomentsExportBrowser.summaryOf(m).contains("qpic.cn"))
        // 正文本身不丢：详情里仍能看到原串
        assertTrue(m.text.contains("qpic.cn"))
    }

    @Test
    fun displayUserStripsWxidAndKeepsBracketNick() {
        val root = tmp.newFolder("momentsName")
        mk(root, "张(三)(wxid_a)", "2026-11-28-2100", "1.txt")
        mk(root, "wxid_only", "2026-11-28-2100", "2.txt")
        mk(root, MomentsLogic.UNKNOWN_USER, "2026-11-28-2100", "3.txt")
        val byDir = MomentsExportBrowser.scan(root.path).moments.associateBy { it.userDir }

        // 昵称本身含括号：只剥最后一对 "(wxid)"，不能截成 "张"
        assertEquals("张(三)", byDir.getValue("张(三)(wxid_a)").displayUser)
        // 只有 wxid：不裸报（§〇）
        assertEquals("未知昵称(wxid_only)", byDir.getValue("wxid_only").displayUser)
        assertEquals("未知用户", byDir.getValue(MomentsLogic.UNKNOWN_USER).displayUser)
    }

    // ----------------------------------- 文件夹式导航（成员 → 日期 → 当天动态）

    @Test
    fun dayGroupsSplitsByDayDescAndKeepsEveryMoment() {
        val root = tmp.newFolder("folders")
        mk(root, "A(wxid_1)", "2026-11-27-1000", "11.txt")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "12.txt")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "13.txt")
        val group = MomentsExportBrowser.groupByUser(
            MomentsExportBrowser.scan(root.path).moments
        ).single()

        val days = MomentsExportBrowser.dayGroups(group.moments)

        assertEquals("两个日期目录 = 两个文件夹", 2, days.size)
        assertEquals("最新日期在前", "2026-11-28-1000", days[0].dayDir)
        assertEquals(2, days[0].count)
        // 同一目录内按 snsId 倒序（和导出/列表一致，最新的在上）
        assertEquals(listOf(13L, 12L), days[0].moments.map { it.snsId })
        // 切文件夹只是分组，不是筛选：切完总数必须一条不少
        assertEquals("切文件夹不能丢条", group.moments.size, days.sumOf { it.count })
        // 成员行上写的「N 天」必须等于真正点进去看到的文件夹数 —— 写死字面量，
        // 否则断言两侧都是 dayGroups(moments).size（f(x)==f(x)），改错了照样绿。
        assertEquals("2026-11-27-1000 与 2026-11-28-1000 共 2 天", 2, group.dayCount)
    }

    @Test
    fun dayGroupsMergesMixedUsersIfMisused() {
        // dayGroups 只按 dayDir 分组，拿不到「人」这个维度。混着传两个人的动态时，
        // 同一天会被并成一个文件夹 —— 这条把 hazard 本身钉住：
        // 将来谁把 UI 改成「先 dayGroups(result.moments)」，跨成员的文件夹就会在这里暴露。
        val root = tmp.newFolder("folders2")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "1.txt")
        mk(root, "B(wxid_2)", "2026-11-28-1000", "2.txt")
        val all = MomentsExportBrowser.scan(root.path).moments

        val mixed = MomentsExportBrowser.dayGroups(all)
        assertEquals("混传会把同一天并成 1 个夹（hazard）", 1, mixed.size)
        assertEquals("并进来的两个人都在里面", 2, mixed[0].count)
        assertEquals("这不是一个成员的夹", 2, mixed[0].moments.map { it.userDir }.distinct().size)

        // 正确用法：先按成员分组，每人各 1 个日期文件夹
        val groups = MomentsExportBrowser.groupByUser(all)
        assertEquals(2, groups.size)
        assertEquals(listOf(1, 1), groups.map { MomentsExportBrowser.dayGroups(it.moments).size })
    }

    @Test
    fun dayFolderSubtitleAddsUpMedia() {
        val root = tmp.newFolder("folders3")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "1.txt")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "img_1_0.jpg")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "img_1_1.jpg")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "2.txt")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "vid_2_0.mp4")
        val d = MomentsExportBrowser.dayGroups(
            MomentsExportBrowser.groupByUser(MomentsExportBrowser.scan(root.path).moments)
                .single().moments
        ).single()

        assertEquals(2, d.count)
        assertEquals(2, d.imageCount)
        assertEquals(1, d.videoCount)
        // 计数要**跨条目累加**，不是只看第一条
        assertEquals("2 条动态 · 2 张图 · 1 个视频", MomentsExportBrowser.dayFolderSubtitle(d))
    }

    @Test
    fun userFolderSubtitleIsShortAndNeverShowsWxid() {
        val root = tmp.newFolder("folders4")
        mk(root, "张三(wxid_abc)", "2026-11-27-1000", "11.txt")
        mk(root, "张三(wxid_abc)", "2026-11-28-1000", "12.txt")
        mk(root, "张三(wxid_abc)", "2026-11-28-1000", "vid_12_0.mp4")
        val g = MomentsExportBrowser.groupByUser(MomentsExportBrowser.scan(root.path).moments).single()

        val sub = MomentsExportBrowser.userFolderSubtitle(g)
        assertTrue("天数/条数要打头：$sub", sub.startsWith("2 天 · 2 条"))
        assertTrue("有视频要提一句：$sub", sub.contains("1 视频"))
        // 副标题是单行 13sp（411dp 屏约 22~26 个汉字宽，实际字符宽度打折），
        // 一旦带上完整年份就会把「N 天 · N 条」挤到省略号后面
        assertTrue("日期只留 MM-dd HH:mm：$sub", sub.contains("11-28 10:00"))
        assertFalse("副标题不该带年份（会挤掉天数/条数）：$sub", sub.contains("2026-"))
        assertFalse("§〇：不许出现 wxid", sub.contains("wxid"))
        assertTrue("副标题过长会被省略号截断：$sub", sub.length <= 32)
    }

    @Test
    fun shortDayKeepsYearForNonStandardNames() {
        assertEquals("10-24 22:12", MomentsExportBrowser.shortDay("2026-10-24-2212"))
        // 认不出来就别截，免得把 "2026-10-24" 切成 "-10-24"
        assertEquals("2026-10-24", MomentsExportBrowser.shortDay("2026-10-24"))
        // 长度刚好 16 但第 10 位不是空格 ⇒ 不是 "yyyy-MM-dd HH:mm" 形状，不能误切
        assertEquals("2026-10-24-abcdx", MomentsExportBrowser.shortDay("2026-10-24-abcdx"))
        assertEquals("手写目录", MomentsExportBrowser.shortDay("手写目录"))
    }

    @Test
    fun mediaTextWordingCoversFourCombinations() {
        assertEquals("无图", MomentsExportBrowser.mediaText(0, 0))
        assertEquals("2 张图", MomentsExportBrowser.mediaText(2, 0))
        assertEquals("3 个视频", MomentsExportBrowser.mediaText(0, 3))
        assertEquals("1 张图 · 2 个视频", MomentsExportBrowser.mediaText(1, 2))
    }

    @Test
    fun bodyOfTreatsExportPlaceholderAsEmpty() {
        // 导出侧对「纯图动态 + 正文只有一个链接」写的是 (无文字) 占位（MomentsLogic.NO_BODY_TEXT），
        // 预览不能把这个占位当成用户写的正文摊在列表上
        val raw = "snsId=1\n作者=张三(wxid_a)\n时间=2026-11-28 10:00\n类型=1 来源=0 localFlag=0\n" +
            "---- 正文 ----\n" + MomentsLogic.NO_BODY_TEXT + "\n---- 媒体 ----\nhttp://x/y.jpg\n"
        assertEquals("", MomentsExportBrowser.bodyOf(raw))
        // 用户真的写了这几个字、只是后面还有内容 ⇒ 不是占位，原样保留
        assertEquals(
            "(无文字) 后面还有字",
            MomentsExportBrowser.bodyOf("---- 正文 ----\n(无文字) 后面还有字\n"),
        )
    }

    @Test
    fun lineSummaryDoesNotRepeatTheTitleLine() {
        val root = tmp.newFolder("linesum")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "1.txt", "只有一句话")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "2.txt", "第一行\n第二行细节")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "img_2_0.jpg")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "3.txt", "第三行\nhttp://shmmsns.qpic.cn/x")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "img_3_0.jpg")
        val by = MomentsExportBrowser.scan(root.path).moments.associateBy { it.snsId }

        // 单行正文：行标题已经把这句话显示了，副标题再写一遍就是「同一行说两遍」
        assertEquals("无图", MomentsExportBrowser.lineSummary(by.getValue(1L)))
        // 有多行：副标题才补充后续内容
        assertEquals("1 张图 · 第二行细节", MomentsExportBrowser.lineSummary(by.getValue(2L)))
        // 纯图动态的后续行是 CDN URL：不摊出来（同 summaryOf 的理由）
        assertEquals("1 张图", MomentsExportBrowser.lineSummary(by.getValue(3L)))
    }

    // ----------------------------------------- 改名目录合并（预览侧兜底）

    @Test
    fun accountKeyOfTakesLastBracketPair() {
        assertEquals("张三(wxid_a) 的键是 wxid_a", "wxid_a", MomentsExportBrowser.accountKeyOf("张三(wxid_a)"))
        // 昵称本身含括号：只能取**最后一对**；取到「三」会让两个不同好友并成一个人
        assertEquals("wxid_a", MomentsExportBrowser.accountKeyOf("张(三)(wxid_a)"))
        // 早期版本只写 wxid（无括号）⇒ 用它自己，才能和「某人(wxid_b)」同键
        assertEquals("wxid_b", MomentsExportBrowser.accountKeyOf("wxid_b"))
        // 认不出来的一律用目录名自身：绝不能落到一个公共占位键
        assertEquals("unknown", MomentsExportBrowser.accountKeyOf(MomentsLogic.UNKNOWN_USER))
        assertEquals("手写目录", MomentsExportBrowser.accountKeyOf("手写目录"))
        assertEquals("李四", MomentsExportBrowser.accountKeyOf("李四"))
        // 昵称以括号结尾且没有 wxid（`张(三)`）：括号里是「三」不是账号，不能当键，
        // 否则 `李(三)` 的键也是「三」，两个人会被并成一张卡片
        assertEquals("张(三)", MomentsExportBrowser.accountKeyOf("张(三)"))
    }

    @Test
    fun accountKeyOfRejectsPureNumberBracket() {
        // R101 P2-8：预览侧曾自带正则 `[A-Za-z0-9_-]{3,64}`，会把 `A(2024)`/`B(2024)` 都解成 "2024"
        // ⇒ 两个按年份建目录的好友被并成一张卡片。判据现已统一到 MomentsLogic.isWxidShaped（必须含字母）。
        assertEquals("A(2024)", MomentsExportBrowser.accountKeyOf("A(2024)"))
        assertEquals("B(2024)", MomentsExportBrowser.accountKeyOf("B(2024)"))
        // 自定义微信号（含字母）仍然要认
        assertEquals("abc-123", MomentsExportBrowser.accountKeyOf("张三(abc-123)"))
        // unknown 不参与整理
        assertEquals("未知用户(unknown)", MomentsExportBrowser.accountKeyOf("未知用户(unknown)"))
    }

    @Test
    fun renamedDirsMergeIntoOneMemberGroup() {
        // 真机场景：好友改名后历史导出留下两个目录，预览页原来并排显示成两个人
        val root = tmp.newFolder("renamed")
        mk(root, "张三(wxid_a)", "2026-11-27-1000", "11.txt")
        mk(root, "张三改名(wxid_a)", "2026-11-28-1000", "12.txt")
        mk(root, "张三改名(wxid_a)", "2026-11-28-1000", "13.txt")
        val groups = MomentsExportBrowser.groupByUser(MomentsExportBrowser.scan(root.path).moments)

        assertEquals("同一 wxid 的两个目录只能出一行", 1, groups.size)
        assertEquals("条数必须相加，不能只显示其中一边", 3, groups[0].moments.size)
        assertEquals("2026-11-28-1000", groups[0].latestDay)
        // 组标题取「最新那条」的目录名：显示改后的昵称，且不裸报 wxid
        assertEquals("张三改名", groups[0].displayUser)
        assertFalse("§〇：标题里不许出现 wxid", groups[0].displayUser.contains("wxid"))
    }

    @Test
    fun renamedDirsWithSameDayDirShareOneDayFolder() {
        // 两个目录写进了同一个 yyyy-MM-dd-HHmm：dayGroups 只按 dayDir 分组 ⇒ 天然并成一个日期文件夹。
        // 这是期望行为；若谁给 dayGroups 加了「按 userDir 再拆一层」，这里会变成 2。
        val root = tmp.newFolder("renamedDay")
        mk(root, "张三(wxid_a)", "2026-11-28-2100", "1.txt")
        mk(root, "张三改名(wxid_a)", "2026-11-28-2100", "2.txt")
        mk(root, "张三改名(wxid_a)", "2026-11-28-2100", "3.txt")
        val g = MomentsExportBrowser.groupByUser(MomentsExportBrowser.scan(root.path).moments).single()

        val days = MomentsExportBrowser.dayGroups(g.moments)
        assertEquals("同名 dayDir 必须并成一个日期文件夹", 1, days.size)
        assertEquals("两个目录的条数相加", 3, days[0].count)
        assertEquals("2026-11-28-2100", days[0].dayDir)
        // 成员行副标题的「N 天」必须等于点进去看到的文件夹数（写死字面量，别 f(x)==f(x)）
        assertEquals(1, g.dayCount)
    }

    @Test
    fun bareWxidDirMergesWithNicknameDir() {
        // 早期导出没拿到昵称，目录名只有 wxid_b；后来拿到昵称写成「某人(wxid_b)」—— 还是同一个人
        val root = tmp.newFolder("bareWxid")
        mk(root, "wxid_b", "2026-11-28-1000", "1.txt")
        mk(root, "某人(wxid_b)", "2026-11-28-1100", "2.txt")
        val groups = MomentsExportBrowser.groupByUser(MomentsExportBrowser.scan(root.path).moments)

        assertEquals("纯 wxid 目录与昵称目录同键", 1, groups.size)
        assertEquals(2, groups[0].moments.size)
        // 最新那条有昵称 ⇒ 整组用昵称，不因为旧目录没昵称就退化成「未知昵称(wxid_b)」
        assertEquals("某人", groups[0].displayUser)
    }

    @Test
    fun unrecognizedDirsAreNotMergedTogether() {
        // 反解不到 wxid 时只能各自为键：并到一起 = 把别人的动态挂到同一个人名下（数据串台）
        val root = tmp.newFolder("unrecognized")
        mk(root, MomentsLogic.UNKNOWN_USER, "2026-11-28-1000", "1.txt")
        mk(root, "手写目录", "2026-11-28-1000", "2.txt")
        mk(root, "李四", "2026-11-28-1000", "3.txt")
        val groups = MomentsExportBrowser.groupByUser(MomentsExportBrowser.scan(root.path).moments)

        assertEquals("认不出来的目录必须各自成组", 3, groups.size)
        assertTrue(groups.any { it.displayUser == "未知用户" })
        assertTrue(groups.any { it.displayUser == "手写目录" })
        assertTrue(groups.any { it.displayUser == "李四" })
        assertEquals("每组各 1 条，没有被别人蹭走", listOf(1, 1, 1), groups.map { it.moments.size })
    }

    @Test
    fun sameNickDifferentWxidStayTwoGroupsAfterKeyGrouping() {
        // 回归保护：改成按 accountKey 分组后，撞名去重逻辑不能被顺带干掉
        val root = tmp.newFolder("clashKey")
        mk(root, "张三(wxid_a)", "2026-11-28-1000", "1.txt")
        mk(root, "张三(wxid_b)", "2026-11-28-1000", "2.txt")
        val groups = MomentsExportBrowser.groupByUser(MomentsExportBrowser.scan(root.path).moments)

        assertEquals("不同 wxid 绝不能因为同名被并成一个人", 2, groups.size)
        assertEquals(2, groups.sumOf { it.moments.size })
        assertEquals(2, groups.map { it.displayUser }.distinct().size)
    }
}
