package com.lx.wxgroup.entry

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.lx.wxgroup.core.ActivityResultRelay
import com.lx.wxgroup.core.HostContext
import java.io.File
import com.lx.wxgroup.data.BackupFlow
import com.lx.wxgroup.data.BackupIO
import com.lx.wxgroup.data.GroupDb
import com.lx.wxgroup.data.Keys
import com.lx.wxgroup.data.Kv
import com.lx.wxgroup.feature.ConvFilter
import com.lx.wxgroup.feature.GroupBar
import com.lx.wxgroup.feature.GroupDetailPage
import com.lx.wxgroup.feature.GroupManager
import com.lx.wxgroup.feature.MainPage
import com.lx.wxgroup.ui.Panel
import com.lx.wxgroup.util.LogX

/**
 * 广播入口：不发广播就开管理页，模块本身没有可启动的 Activity。
 *
 * 触发方式（验证脚本用的就是这个）：
 *   adb shell am broadcast -a com.lx.wxgroup.action.OPEN_GROUPS -p com.tencent.mm
 *   adb shell am broadcast -a com.lx.wxgroup.action.OPEN_GROUPS -p com.tencent.mm --el group_id 1
 *
 * 三个坑：
 * 1. **必须动态注册**（registerReceiver），Manifest 静态注册在 Android 8+ 收不到隐式广播。
 * 2. **Android 13+ 必须用 RECEIVER_EXPORTED 注册**，否则默认不导出，
 *    adb shell（uid 2000）发过来的广播会被 AMS 直接丢掉，表现为「发了没反应」。
 *    这里写的是字面量 2 而不是 Context.RECEIVER_EXPORTED —— 那个常量 API 33 才有，
 *    在旧系统上读它会抛 NoSuchFieldError。
 * 3. **微信在后台时没有前台 Activity**，这时候弹 Dialog 会 BadTokenException。
 *    所以先把微信拉回前台，延迟 1.5s 再弹。
 */
object EntryReceiver {

    const val ACTION = "com.lx.wxgroup.action.OPEN_GROUPS"
    const val EXTRA_GROUP_ID = "group_id"

    /** M3：强制重画聊天页顶部的分组条（新建/删除分组后不想等自动刷新时用） */
    const val ACTION_BAR = "com.lx.wxgroup.action.BAR"

    /** M3：切换分组显示模式。--es mode bar|list（横条 <-> 聊天列表内分组行） */
    const val ACTION_MODE = "com.lx.wxgroup.action.MODE"
    const val EXTRA_MODE = "mode"

    /** M4-C：只看某个分组的会话（--el group_id N，0 = 显示全部） */
    const val ACTION_FILTER = "com.lx.wxgroup.action.FILTER"

    /**
     * 打开模块主界面（六行）。锚点 S3（微信「+」菜单）定位前，这是唯一的入口：
     *   adb shell am broadcast -a com.lx.wxgroup.action.PANEL -p com.tencent.mm
     * S3 打通后由菜单直接调 `Panel.open(MainPage)`，这个广播入口随之删除。
     */
    const val ACTION_PANEL = "com.lx.wxgroup.action.PANEL"

    /** 定位探针。--es op convtime  → 打印会话对象的全部字段，用于找会话时间字段（S10） */
    const val ACTION_PROBE = "com.lx.wxgroup.action.PROBE"

    /** M5：备份与恢复。--es op export|list|restore|plan|selftest [--es file 绝对路径] [--ez replace true] */
    const val ACTION_BACKUP = "com.lx.wxgroup.action.BACKUP"
    const val EXTRA_OP = "op"
    const val EXTRA_FILE = "file"
    const val EXTRA_REPLACE = "replace"

    /**
     * 二级子命令。各功能的探针各有自己的约定（`quiet` 用 `sub2`），
     * 备份这边也统一读这个名字，避免再造一个。
     */
    const val EXTRA_SUB2 = "sub2"

    /** Context.RECEIVER_EXPORTED 的值，写成字面量是为了兼容低版本（见注释 2） */
    private const val FLAG_EXPORTED = 2

    private const val RELAUNCH_DELAY_MS = 1500L

    /**
     * 把「要读写微信消息库」的诊断动作丢到后台线程。
     *
     * ⚠️ BroadcastReceiver 的 `onReceive` 跑在**主线程**，而 ardump / arins / archeck /
     * ardel 都要去查/写微信几十万行的 `message` 表，同步干会把微信卡出 ANR ——
     * 而且这类 ANR 只在你手动敲 adb 命令时才会出现，极容易被当成「微信自己抽风」。
     */
    private fun io(block: () -> Unit) {
        Thread {
            runCatching(block).onFailure {
                LogX.w("PROBE io failed: ${it.javaClass.simpleName}")
            }
        }.start()
    }

    /**
     * 取一个 long 型附加参数。
     *
     * ⚠️ 不能用 `getLongExtra` 配 adb 的 `--ei`：存进去的是 Integer，
     * 而 getLongExtra 遇到非 Long 会**静默返回默认值 0**（ardel 踩过：「删单条」变「删全部」）。
     */
    private fun firstLong(intent: Intent, key: String): Long =
        when (val raw = intent.extras?.get(key)) {
            is Long -> raw
            is Int -> raw.toLong()
            is String -> raw.toLongOrNull() ?: 0L
            else -> 0L
        }

    fun register(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                runCatching { handle(c, intent) }
                    .onFailure { LogX.e("ENTRY handle failed", it) }
            }
        }
        val filter = IntentFilter(ACTION)
        filter.addAction(ACTION_BAR)
        filter.addAction(ACTION_MODE)
        filter.addAction(ACTION_FILTER)
        filter.addAction(ACTION_BACKUP)
        filter.addAction(ACTION_PROBE)
        filter.addAction(ACTION_PANEL)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, FLAG_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter)
            }
            LogX.i("ENTRY registered $ACTION")
        }.onFailure { LogX.e("ENTRY register failed", it) }
    }

    private fun handle(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_BAR -> {
                LogX.i("ENTRY BAR refresh")
                GroupBar.refreshAll()
                return
            }
            ACTION_MODE -> {
                val mode = intent.getStringExtra(EXTRA_MODE) ?: return
                LogX.i("ENTRY MODE -> $mode")
                GroupBar.setMode(mode)
                return
            }
            ACTION_FILTER -> {
                val id = intent.getLongExtra(EXTRA_GROUP_ID, 0L)
                LogX.i("ENTRY FILTER -> $id")
                ConvFilter.setGroup(id)
                return
            }
            ACTION_BACKUP -> {
                val op = intent.getStringExtra(EXTRA_OP) ?: return
                backup(context, op, intent)
                return
            }
            ACTION_PROBE -> {
                val op = intent.getStringExtra(EXTRA_OP) ?: return
                // R70 payload 变异探针（非只读/主动注入/禁连发）：handles() 真正参与接线判定。
                // 与 op=gconv 同款走 io{} 起线程；禁止 post 到 GroupConvStore 业务线程。
                if (com.lx.wxgroup.probe.GconvDeleteProbe.handles(op)) {
                    val sub = intent.getStringExtra("sub")
                    io {
                        for (l in com.lx.wxgroup.probe.GconvDeleteProbe.run(sub)) {
                            LogX.i(l)
                        }
                    }
                    return
                }
                when (op) {
                    // 清空落盘日志并归零计数。测试前发一条即可，
                    // 不用再 force-stop 两次重启微信（省 30 秒，也避开模块重载的不确定性）。
                    "logclear" -> {
                        val n = com.lx.wxgroup.util.LogX.reset()
                        com.lx.wxgroup.util.LogX.i("PROBE logclear 已清 $n 行")
                    }
                    "convtime" -> {
                        for (line in com.lx.wxgroup.probe.ConvTimeProbe.dump()) {
                            LogX.i("PROBE $line")
                        }
                    }
                    // R53 竞品操作点观测（纯只读）：微X 静态被 native 壳加密，改从宿主侧看它。
                    //   --es op xh --es sub hook [--es val com.fkzhang] [--ei n 60]
                    //     → 读 XposedBridge 的全局 hook 表，列出微X 已挂的 Member
                    //   --es op xh --es sub row [--ei n 30]
                    //     → dump 会话列表 adapter 链 + 每可见行的 viewType/tag/item
                    // 走 io{} 起线程：row 那条要回主线程跑并等 latch，在 onReceive 主线程里
                    // 直接等会把广播卡成 ANR。
                    "xh" -> {
                        val sub = intent.getStringExtra("sub") ?: "hook"
                        val f = intent.getStringExtra("val").orEmpty()
                        val n = intent.getIntExtra("n", 60)
                        io {
                            for (l in com.lx.wxgroup.probe.HookListProbe.run(sub, f, n)) {
                                LogX.i("XH $l")
                            }
                        }
                    }
                    // R54 阶段0：伪会话写库探针。只碰 `wxgrp_` 前缀的行，删/改都带备份。
                    // sub=stat|trial|rename|clean|sql；返回行已自带 "GCONV " 前缀，别再拼。
                    "gconv" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        val v = intent.getStringExtra("val")
                        val s = intent.getStringExtra("sql")
                        val n = intent.getIntExtra("n", 60)
                        io {
                            for (l in com.lx.wxgroup.probe.GroupConvProbe.run(sub, v, s, n)) {
                                LogX.i(l)
                            }
                        }
                    }
                    // R54：生产侧伪会话同步入口。与阶段0 探针 op=gconv 分开，避免 sub 冲突：
                    // 这里只调 GroupConvStore（真业务），那边是可控的写库实验探针。
                    "gcs" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        // R54：只 post 到 GroupConvStore 的单一后台线程，不等待、不另起 io{}。
                        // 手动 sync 用 force=true 绕过节流（验收 SOP 依赖它立即灌库）。
                        runCatching {
                            when (sub) {
                                "sync" -> com.lx.wxgroup.feature.GroupConvStore.postSync(force = true)
                                "clean" -> com.lx.wxgroup.feature.GroupConvStore.postClean()
                                else -> com.lx.wxgroup.feature.GroupConvStore.postStat()
                            }
                        }.onFailure { LogX.w("ENTRY gcs fail: ${it.javaClass.simpleName}") }
                    }
                    // R66：统一只读取证探针 HCR（微X即时显示 vs 我方 wxgrp_ 通知链）。
                    // --es op hcr --es sub on|off|sqlwatch|sqlwatchoff(或 sqlwatch_off)；无 sub/其它 → 打 enabled + 各 hook 挂没挂上。
                    // sqlwatch → 开 R89 阶段0 的 SQL 原文探针；sqlwatchoff|sqlwatch_off → 关。
                    // ⚠️ sqlWatch 是本探针**唯一持久化**的开关（Kv 键 probe.hcr.sqlwatch，不登记 Prefs）：
                    //    主列表全量查询只在冷启首屏发生，探针必须能在冷启前 armed。
                    //    ⇒ 取证结束必须显式 sqlwatchoff，否则每次冷启都会持续抓 SQL。
                    // 两个关闭 sub 都认：docs §0.3/§0.5 用 sqlwatchoff，必须兼容，否则关闭命令静默落入 else→status。
                    // 探针只打日志、不改 param、不主动调宿主方法；enabled 仍不持久化，冷启即静默。
                    "hcr" -> {
                        val sub = intent.getStringExtra("sub") ?: "status"
                        when (sub) {
                            "on" -> com.lx.wxgroup.probe.HostCacheRefreshProbe.turn(true)
                            "off" -> com.lx.wxgroup.probe.HostCacheRefreshProbe.turn(false)
                            "sqlwatch" -> com.lx.wxgroup.probe.HostCacheRefreshProbe.turnSqlWatch(true)
                            "sqlwatchoff", "sqlwatch_off" -> com.lx.wxgroup.probe.HostCacheRefreshProbe.turnSqlWatch(false)
                            else -> for (l in com.lx.wxgroup.probe.HostCacheRefreshProbe.status()) {
                                LogX.i(l)
                            }
                        }
                    }
                    // R89：查询层隐藏的**内存 A/B 开关**（不写 Kv）。
                    //   --es op convsqlhide --es sub on|off|status；无 sub/其它 → status
                    // 持久化开关是 Keys.GCONV_SQL_HIDE（设置页 / 冷启生效），两者独立：
                    // 本 op 只在当前进程内存翻转，冷启复位到 Keys.GCONV_SQL_HIDE 决定的值。
                    "convsqlhide" -> {
                        val sub = intent.getStringExtra("sub") ?: "status"
                        runCatching {
                            when (sub) {
                                "on" -> com.lx.wxgroup.feature.ConvSqlHide.turn(true)
                                "off" -> com.lx.wxgroup.feature.ConvSqlHide.turn(false)
                                else -> for (l in com.lx.wxgroup.feature.ConvSqlHide.status()) {
                                    LogX.i(l)
                                }
                            }
                        }.onFailure { LogX.w("ENTRY convsqlhide fail: ${it.javaClass.simpleName}") }
                    }
                    // R73：图片 NetScene 只读取证探针 INP（默认关，冷启静默）。
                    // --es op inp --es sub on|off；无 sub/其它 → 打 enabled + hook 挂没挂上。
                    "inp" -> {
                        val sub = intent.getStringExtra("sub") ?: "status"
                        when (sub) {
                            "on" -> com.lx.wxgroup.probe.ImageNetSceneProbe.turn(true)
                            "off" -> com.lx.wxgroup.probe.ImageNetSceneProbe.turn(false)
                            else -> for (l in com.lx.wxgroup.probe.ImageNetSceneProbe.status()) {
                                LogX.i(l)
                            }
                        }
                    }
                    // R73：真机观察「微X图片转发为何清晰」只读取证探针（默认关，冷启静默）。
                    // --es op microimg --es sub on|off；无 sub/其它 → 回显 enabled + 13 hook 挂没挂上。
                    // 探针只打日志、不改 param、不主动调宿主方法；不持久化，冷启即静默。
                    "microimg" -> {
                        val sub = intent.getStringExtra("sub") ?: "status"
                        when (sub) {
                            "on" -> com.lx.wxgroup.probe.MicroXImageObserveProbe.turn(true)
                            "off" -> com.lx.wxgroup.probe.MicroXImageObserveProbe.turn(false)
                            else -> for (l in com.lx.wxgroup.probe.MicroXImageObserveProbe.status()) {
                                LogX.i(l)
                            }
                        }
                    }
                    // R77 stock CDN 只读取证探针（默认关，冷启静默）。
                    // --es op stockcdn --es sub on|off；无 sub/其它 → 回显 enabled + 6 hook 挂没挂上。
                    // 探针只打日志、不改 param、不主动调宿主方法；不持久化，冷启即静默。
                    "stockcdn" -> {
                        val sub = intent.getStringExtra("sub") ?: "status"
                        when (sub) {
                            "on" -> com.lx.wxgroup.probe.StockCdnProbe.turn(true)
                            "off" -> com.lx.wxgroup.probe.StockCdnProbe.turn(false)
                            else -> for (l in com.lx.wxgroup.probe.StockCdnProbe.status()) {
                                LogX.i(l)
                            }
                        }
                    }
                    // R86c Q4b 三只读探针（默认关、冷启静默、运行时广播开）。
                    //   --es op r86c --es sub on|off|stat
                    //   on/off 同时翻转 P-FS(StockCdnProbe.r86cEnabled) 与 P-R0/P-R0ID(ForwardCdnFieldHook.probeEnabled)。
                    //   stat 回显两个 flag；取证完务必发 off（否则本进程持续打日志，冷启才复位）。
                    "r86c" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        when (sub) {
                            "on" -> {
                                com.lx.wxgroup.probe.StockCdnProbe.turnR86c(true)
                                com.lx.wxgroup.core.ForwardCdnFieldHook.turnProbe(true)
                                LogX.i("R86C OP on fs=true r0=true")
                            }
                            "off" -> {
                                com.lx.wxgroup.probe.StockCdnProbe.turnR86c(false)
                                com.lx.wxgroup.core.ForwardCdnFieldHook.turnProbe(false)
                                LogX.i("R86C OP off fs=false r0=false")
                            }
                            else -> LogX.i(
                                "R86C OP stat fs=${com.lx.wxgroup.probe.StockCdnProbe.r86cEnabled} " +
                                    "r0=${com.lx.wxgroup.core.ForwardCdnFieldHook.probeEnabled}"
                            )
                        }
                    }
                    // R86b B6 checkExist 最小步只读取证探针（默认关，冷启静默，运行时广播开）。
                    //   --es op b6step --es sub on|off|stat [--es talker <wxid>] [--el svrid <long>]
                    //   sub=on：先 turn(true) 再 arm(talker, svrid)；缺 talker/svrid 打 WARN 说明缺参。
                    //   sub=off：turn(false)；sub=stat/其它：回显 status()。
                    // ⚠️ talker 用 --es（adb shell 会二次解析，值要包一层单引号）；svrid 用 --el（signed long）。
                    // 本探针不持久化开关，与 StockCdnProbe 同：关掉后冷启即静默，Keys 不新增键。
                    "b6step" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        when (sub) {
                            "on" -> {
                                val talker = intent.getStringExtra("talker")
                                val svrid = firstLong(intent, "svrid")
                                com.lx.wxgroup.probe.B6CheckExistProbe.turn(true)
                                if (talker.isNullOrBlank() || svrid <= 0L) {
                                    LogX.w(
                                        "ENTRY b6step on 缺参 talker=${talker ?: "null"} svrid=$svrid " +
                                            "(需 --es talker <wxid> --el svrid <long>)"
                                    )
                                } else {
                                    com.lx.wxgroup.probe.B6CheckExistProbe.arm(talker, svrid)
                                }
                            }
                            "off" -> com.lx.wxgroup.probe.B6CheckExistProbe.turn(false)
                            else -> for (l in com.lx.wxgroup.probe.B6CheckExistProbe.status()) {
                                LogX.i(l)
                            }
                        }
                    }
                    // R76 P3 字节落盘开关（仿 microimg / inp 写法）：
                    //   --es op p3 --es sub on|off；无 sub → 回显当前 enabled
                    //   --es op p3on / p3off → 直接开/关（真机反向对照用）
                    "p3" -> {
                        val sub = intent.getStringExtra("sub") ?: "status"
                        when (sub) {
                            "on" -> Kv.putBool(Keys.FORWARD_P3_BIGIMG, true)
                            "off" -> Kv.putBool(Keys.FORWARD_P3_BIGIMG, false)
                            else -> LogX.i(
                                "PROBE P3 enabled=${Kv.getBool(Keys.FORWARD_P3_BIGIMG)} " +
                                    "key=${Keys.FORWARD_P3_BIGIMG}"
                            )
                        }
                    }
                    "p3on" -> {
                        Kv.putBool(Keys.FORWARD_P3_BIGIMG, true)
                        LogX.i("PROBE P3 enabled=true")
                    }
                    "p3off" -> {
                        Kv.putBool(Keys.FORWARD_P3_BIGIMG, false)
                        LogX.i("PROBE P3 enabled=false")
                    }
                    // R86c 第4轮独立开关（m1.e before / field_fullpath / 45522B/cff4f5a5），默认关、冷启静默。
                    //   --es op hevc --es sub on|off|stat；无 sub/其它 → 回显 enabled + pending 数 + Key。
                    // 只翻转 ForwardCdnFieldHook 的内存 @Volatile hevcEnabled（不写库、不写宿主）；
                    // 启动默认值由 Keys.FORWARD_TASK_FULLPATH_HEVC 决定（默认 false）。
                    "hevc" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        when (sub) {
                            "on" -> com.lx.wxgroup.core.ForwardCdnFieldHook.turn(true)
                            "off" -> com.lx.wxgroup.core.ForwardCdnFieldHook.turn(false)
                            else -> for (l in com.lx.wxgroup.core.ForwardCdnFieldHook.status()) {
                                LogX.i(l)
                            }
                        }
                    }
                    // K9 验证期临时入口：设备里没有 sqlite3，改配置只能从模块内部写 Kv。
                    // 验证完随本分支一起删除。
                    "kvset" -> {
                        val key = intent.getStringExtra("key") ?: return
                        val v = intent.getStringExtra("val") ?: ""
                        com.lx.wxgroup.data.Kv.putString(key, v)
                        LogX.i("PROBE kvset $key=$v -> now=${com.lx.wxgroup.data.Kv.getString(key)}")
                        // 改完立刻重读，不用重启微信（防撤回的开关走这条）
                        runCatching { com.lx.wxgroup.feature.AntiRevoke.refresh() }
                        runCatching { com.lx.wxgroup.feature.SnsGuard.refresh() }
                        // 「显示未读」是分组行角标的开关：改完必须让会话列表 rebuild，
                        // 否则开关改了但列表不重绘 → 验收会得出「开关无效」的**假阴性**。
                        // （rebuild() 里的重建指纹已包含该开关值，不会被「指纹相同」短路。）
                        runCatching { com.lx.wxgroup.feature.ConvFilter.refresh() }
                        // 6.4 朋友圈三项：定时刷新/自动加载是 TTL 缓存，热刷立刻生效；
                        // 自动导出的根目录/名单同理
                        runCatching { com.lx.wxgroup.feature.MomentsAuto.refresh() }
                        runCatching { com.lx.wxgroup.feature.MomentsExport.refresh() }
                        // 「显示撤回提示」也是反着生效的开关（关=隐藏），同样要立刻重读。
                        // ⚠️ 用 invalidate 而不是 refresh：清单可能刚增删过提示行，缓存要失效
                        runCatching { com.lx.wxgroup.feature.AntiRevokeHint.invalidate() }
                        // R21d 角标：`antirevoke.show_hint` 同时是 `HintBadge.on()` 的输入之一。
                        // ⚠️ `enabled` 是 30 秒 TTL 缓存 —— 不在这里主动 refresh，则改完开关后
                        //    30 秒内 `on()` 仍返回旧值，sweep 也不摘角标 ⇒ 验收会得出
                        //    「开关无效」的**假阴性**（R21d 真机实测踩过：hint=false 但角标还在）。
                        // refresh() 内部 enabled=false 时会调 ensureSweep()，2 秒后自动摘干净。
                        runCatching { com.lx.wxgroup.feature.HintBadge.refresh() }
                        // 「恢复默认显示」要立刻把库里那些消息改写/还原一次（内部走后台线程）。
                        // ⚠️ 走 sync 而不是直接 applyView：sync 内部有「目标状态已对齐」判断，
                        // 重复调用不会把库反复改写两遍
                        if (key == com.lx.wxgroup.data.Keys.ANTIREVOKE_RESTORE_VIEW) {
                            runCatching {
                                com.lx.wxgroup.feature.RevokeRescue.sync(v == "true")
                            }
                        }
                    }
                    // ---- R21c 语音文件备份 / 还原（VoiceBackup）----
                    //   --es op voicebak --es sub backup  --es sql <imgPath>
                    //   --es op voicebak --es sub restore --es sql <imgPath>
                    //   --es op voicebak --sub 空 = 列出已备份的文件
                    // ⚠️ 必须后台线程：要读文件系统（列目录最坏几百 ms）
                    "voicebak" -> {
                        val sub = intent.getStringExtra("sub") ?: "ls"
                        val img = intent.getStringExtra("sql")
                        io {
                            when (sub.lowercase()) {
                                "backup" -> LogX.i(
                                    "PROBE voicebak backup img=$img ok=" +
                                        com.lx.wxgroup.feature.VoiceBackup.backup(34, img)
                                )
                                "restore" -> LogX.i(
                                    "PROBE voicebak restore img=$img ok=" +
                                        com.lx.wxgroup.feature.VoiceBackup.restore(img)
                                )
                                // 一次性验完整条链的三段：源在不在 → 备份在不在 → 还原能不能成。
                                // 用来在**不依赖撤回动作**的情况下验证路径规则/账号目录推导。
                                "chain" -> {
                                    val st = com.lx.wxgroup.feature.VoiceBackup.probeChain(img)
                                    LogX.i("PROBE voicebak chain img=$img $st")
                                }
                                else -> LogX.i(
                                    "PROBE voicebak " + com.lx.wxgroup.feature.VoiceBackup.stat()
                                )
                            }
                        }
                    }
                    // ---- R24 群聊数据源（ChatroomSource）----
                    //   --es op room --es sub sync     # 立即全表扫 rcontact 补群聊（几百 ms）
                    //   --es op room --es sub list     # 前 8 个群聊样本
                    // ⚠️ sync / list 要查微信库，必须丢后台线程（广播主线程会 ANR）
                    "room" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        when (sub.lowercase()) {
                            "sync" -> io {
                                val n = com.lx.wxgroup.core.ChatroomSource.syncBlocking(force = true)
                                LogX.i("PROBE room sync written=$n")
                                LogX.i("PROBE " + com.lx.wxgroup.core.ChatroomSource.stat())
                            }
                            "list" -> io {
                                LogX.i("PROBE " + com.lx.wxgroup.core.ChatroomSource.sampleText(8))
                            }
                            // 诊断：群名读成空的根因定位（列清单 + 群行原始值）
                            "schema" -> io {
                                LogX.i("PROBE " + com.lx.wxgroup.core.ChatroomSource.schemaText())
                            }
                            // 诊断：按 wxid 精确查 rcontact（--es w "a@chatroom,b@chatroom"）
                            "row" -> io {
                                val w = (intent.getStringExtra("w") ?: "").split(",")
                                    .map { it.trim() }.filter { it.isNotEmpty() }.toTypedArray()
                                LogX.i("PROBE " + com.lx.wxgroup.core.ChatroomSource.rowText(*w))
                            }
                            else -> LogX.i("PROBE " + com.lx.wxgroup.core.ChatroomSource.stat())
                        }
                    }
                    // A15 全量 hook 点取证（临时的，结论固化后随探针一起删除）：
                    // --es sub on|off|flush|tree|win|clear [--es sec 30]
                    "menuhunt" -> {
                        val sub = intent.getStringExtra("sub") ?: "on"
                        val sec = intent.getIntExtra("sec", 30)
                        com.lx.wxgroup.probe.MenuHuntProbe.command(sub, sec)
                    }
                    // 「消息免打扰」开关 setter 栈回溯（hook 公开 API，定位微信处理类）
                    // --es sub on|off|stat [--ei sec 60]
                    // 真免打扰 setter 验证（core.RealMuteSetter，复刻微信自己的开关）：
                    // --es sub dndread|dndset --es val <chatroomId> [--es sub2 off|f0|f1]
                    // --es sub dndhook   （hook 工厂，看微信自己点开关时传的 int）
                    "mute" -> {
                        val sub = intent.getStringExtra("sub") ?: "on"
                        val sec = intent.getIntExtra("sec", 60)
                        val v = intent.getStringExtra("val")
                        val sub2 = intent.getStringExtra("sub2")
                        com.lx.wxgroup.probe.MuteSetterProbe.command(sub, sec, v, sub2)
                    }
                    // S5① 防撤回取证：抓「撤回」的写库与提示渲染调用栈
                    // --es sub on|off|flush|stat|clear [--ei sec 90]
                    "revoke" -> {
                        val sub = intent.getStringExtra("sub") ?: "on"
                        val sec = intent.getIntExtra("sec", 90)
                        com.lx.wxgroup.probe.RevokeHuntProbe.command(sub, sec)
                    }
                    // 6.2 朋友圈防撤回取证：哪个库 / 哪张表 / 删除时写了什么
                    // --es sub on|off|flush|stat|tables|sample|clear [--ei sec 150]
                    "sns" -> {
                        val sub = intent.getStringExtra("sub") ?: "on"
                        val sec = intent.getIntExtra("sec", 150)
                        // ⚠️ tables / sample 要遍历所有库查 sqlite_master + pragma，
                        // 必须丢后台线程，否则广播主线程 ANR（防撤回那次踩过）
                        val t = intent.getStringExtra("table")
                        io { com.lx.wxgroup.probe.SnsHuntProbe.command(sub, sec, t) }
                    }
                    // K3 微信标签数据源：names=全部映射；of=联系人标签+原始 id 串；stat=缓存状态
                    // --es sub of --es user <wxid>
                    // 版本漂移诊断仍保留 info|rows|sql 等只读命令
                    "label" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        val sec = intent.getIntExtra("sec", 60)
                        val t = intent.getStringExtra("table")
                        val s = intent.getStringExtra("sql")
                        val n = intent.getIntExtra("n", 5)
                        val user = intent.getStringExtra("user")
                        io {
                            com.lx.wxgroup.probe.LabelHuntProbe.command(
                                sub, sec, t, s, n, user
                            )
                        }
                    }
                    // 朋友圈动态防删除（SnsGuard，R42 路线甲：写时拦截）
                    // ⚠️ sub 是**唯一的**子命令参数，本分支不存在路由/子命令混用的问题
                    //    （同文件 op=quiet 那个是例外，见那里关于 sub2 的说明）
                    // --es sub stat = 状态；cmts = 评论表取证；mid/mpath/hit = A4 图片缓存取证
                    // --es sub block/blockstat/trace = 写时拦截账本（见 SnsBlockProbe）
                    // 朋友圈界面 View 结构取证（为「[已删除]标签」做准备）
                    // --es sub tree = 完整树；tagged = 只打带 snsId 的节点
                    "snsv" -> {
                        val sub = intent.getStringExtra("sub") ?: "tree"
                        val n = intent.getIntExtra("n", 240)
                        io {
                            when (sub) {
                                "tagged" -> com.lx.wxgroup.probe.SnsViewProbe.tagged(n)
                                "ids" -> com.lx.wxgroup.probe.SnsViewProbe.ids(n)
                                "recycler" -> com.lx.wxgroup.probe.SnsViewProbe.recycler(n)
                                "tagdump" -> com.lx.wxgroup.probe.SnsViewProbe.tagDump(
                                    intent.getStringExtra("cls") ?: "", n
                                )
                                else -> com.lx.wxgroup.probe.SnsViewProbe.tree(n)
                            }
                        }
                    }
                    "snsg" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        val n = intent.getIntExtra("n", 20)
                        // sub=block 的开关参数（sub2=on|off）
                        val sub2 = intent.getStringExtra(EXTRA_SUB2)
                        io {
                            when (sub) {
                                "stat" -> LogX.i("SNSG " + com.lx.wxgroup.feature.SnsGuard.stat())
                                // 评论表取证（列名 + 最近几行）
                                "cmts" -> for (l in com.lx.wxgroup.feature.SnsGuard.comments(n)) {
                                    LogX.i(l)
                                }
                                // **A4 取证（R19）**：扫**当前 SnsInfo** 的 content 抽 mediaId 数字串候选。
                                // ⚠️ 与 `op=moments sub=snsprobe` 的区别：那个扫**归档表**（已被删的动态），
                                //    这个扫**当前朋友圈**（与 sns 磁盘缓存同期的图）⇒ 才可能对上文件名。
                                // --es sub mid --ei n 8
                                "mid" -> for (l in com.lx.wxgroup.feature.SnsGuard.probeMediaIds(n)) {
                                    LogX.i(l)
                                }
                                // A4 第二步：递归定位 mediaId 在 content 里的**字段路径**
                                // --es sub mpath --ei n 5
                                "mpath" -> for (l in com.lx.wxgroup.feature.SnsGuard.probeMediaPaths(n)) {
                                    LogX.i(l)
                                }
                                // **A4 端到端验收**：解 mediaId → 与磁盘缓存对账 → `hit>0` 才算 A4 通
                                // --es sub hit --ei n 10
                                "hit" -> for (l in com.lx.wxgroup.feature.SnsGuard.probeHit(n)) {
                                    LogX.i(l)
                                }
                                // ── R42 路线甲实测：写时拦截 sourceType（见 docs/_r42_block_impl.md）──
                                // --es sub block --es sub2 on|off   = 切开关（独立于「防止朋友圈动态撤回」）
                                // --es sub blockstat                = 4 行计数 + 最近 10 个事件（≤16 行）
                                // --es sub trace --el id <snsId>    = 每 30s 点查一次，最多 30 分钟；id=0 停
                                "block" -> LogX.i(
                                    com.lx.wxgroup.feature.SnsBlockProbe.switch(sub2)
                                )
                                "blockstat" -> for (l in com.lx.wxgroup.feature.SnsBlockProbe.stat()) {
                                    LogX.i(l)
                                }
                                "trace" -> for (l in com.lx.wxgroup.feature.SnsBlockProbe.trace(
                                    firstLong(intent, "id")
                                )) LogX.i(l)
                                else -> LogX.i("SNSG unknown sub=$sub")
                            }
                        }
                    }
                    // ⛔ op=cdn 已删（2026-10-27）：整条朋友圈图片 CDN 通路判死并整块删除，
                    //    探针随 `probe/SnsCdnProbe.kt` 一并移除。⛔ 勿按 git 历史恢复，理由见 HookEntry.kt。
                    // ---- 6.2 防撤回：朋友圈**评论**防删除 + 评论 [已删除] 标签 ----
                    // ⛔ 2026-10-24 用户决定物理删除评论域代码（SnsCommentGuard / SnsCommentTag /
                    //    SnsCommentLogic / SnsCommentLabelLogic + 两个测试）。
                    //    ⚠️ 这里**故意保留一个显式提示分支**、而不是整段删掉：
                    //    整段删掉后 `op=snsc` 会落到 when 的 default（若将来 default 变成
                    //    「未知 op」告警）或干脆静默，而老脚本/老文档里还写着这个 op
                    //    ⇒ 排查的人会以为「模块没生效」而不是「这个功能已被删除」。
                    //    留一句明确日志，把排查方向直接掰正。
                    "snsc" -> LogX.w(
                        "OP snsc 已移除：朋友圈评论防删除 / [已删除]标签功能于 2026-10-20 停止，" +
                            "代码于 2026-10-24 物理删除。若仍需取证评论表，用 op=sns --es sub cmts"
                    )
                    // ---- 6.1 聊天：拍一拍 / 被@静音 / 免打扰时段 / 新加群自动免打扰 ----
                    // --es sub at|pat|dnd|grp     路由到哪个功能（默认 at）
                    //                            给个其它值（如 all）→ 四项各打一遍
                    // --es sub2 <该功能的子命令>   默认 status
                    //
                    // ⚠️ sub 与「功能自己的子命令」是两个参数，不能混：
                    // 早先只用 sub 时，sub=pat 会走进回退分支、并把 "pat" 当成
                    // 子命令传给 probe()，结果四项都只打印各自用法串；后来把实参
                    // 硬编码成 "status"，又让 dbltap / extras / window 这些子命令
                    // 永远传不进去（拍一拍取证卡死在这里）。现在 sub 只管路由，
                    // 子命令走独立的 sub2。
                    //
                    //   --es op quiet --es sub pat --es sub2 dbltap   # 打开拍一拍取证
                    //   --es op quiet --es sub pat --es sub2 dbltapoff
                    //   --es op quiet --es sub dnd --es sub2 window   # 查免打扰时段
                    //   --es op quiet --es sub at  --es sub2 extras   # 取证通知 extras
                    //
                    // 这四个都是纯内存状态，主线程直接打没问题
                    "quiet" -> {
                        val sub = intent.getStringExtra("sub") ?: "at"
                        val arg = intent.getStringExtra("sub2") ?: "status"
                        when (sub.lowercase()) {
                            "pat" -> LogX.i("QUIET " + com.lx.wxgroup.feature.PatBlock.probe(arg))
                            "at" -> LogX.i(
                                "QUIET " + com.lx.wxgroup.feature.MuteAt.probe(
                                    arg, intent.getStringExtra("val")
                                )
                            )
                            "dnd" -> LogX.i("QUIET " + com.lx.wxgroup.feature.DndWindow.probe(arg))
                            "grp" -> LogX.i(
                                "QUIET " + com.lx.wxgroup.feature.AutoDndGroup.probe(
                                    arg, intent.getStringExtra("val")
                                )
                            )
                            // 未知 sub：四项都过一遍（同样用 arg 当子命令）
                            else -> {
                                LogX.i("QUIET " + com.lx.wxgroup.feature.PatBlock.probe(arg))
                                LogX.i("QUIET " + com.lx.wxgroup.feature.MuteAt.probe(arg))
                                LogX.i("QUIET " + com.lx.wxgroup.feature.DndWindow.probe(arg))
                                LogX.i("QUIET " + com.lx.wxgroup.feature.AutoDndGroup.probe(arg))
                            }
                        }
                    }
                    // ---- 6.3 红包：领取界面自动点「拆红包」----
                    "redpacket" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        LogX.i("REDPK " + com.lx.wxgroup.feature.RedPacket.probe(sub))
                    }
                    // ---- 6.3 红包：只有 UI 层（见上面 "redpacket"），消息层永久不做 ----
                    // ⛔ 2026-10-20 用户决定：消息层「自动抢红包」永久不做，勿恢复（LuckyLogic/LuckyProbe 已删除）。
                    //    曾有 op=lucky 的「消息层决策引擎」探针（LuckyProbe + LuckyLogic），2026-10-19 整块删除：
                    //    `decide()` 在生产代码里零调用点，6 个配置项（decide/type_codes/text_markers/allow/exclude/max_attempts）
                    //    只是"打开也不会有任何效果"的空壳，容易让人以为功能能做而实际不做。
                    //    ⛔ 勿按 git 历史恢复（如 86e7808 的 LuckyLogic.kt）：该恢复指令已作废。
                    //    需求 6.3 只剩 UI 层：用户手动点开红包后自动点「开」，由 feature/RedPacketLogic.kt 实现。
                    // ---- 6.4 朋友圈：定时刷新 / 自动加载 / 自动导出 ----
                    // --es sub stat|env|act|refresh|load|rvmethods|export|img|scan|path [--ei n 5]
                    // ⚠️ refresh/load 会撩微信前台或甩列表，img/scan 要读库 → 都走后台线程
                    "moments" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        val n = intent.getIntExtra("n", 5)
                        // ⚠️ snsId 是 Long 且可能为负，用 `--el id`（getLongExtra 配 --ei 会静默得 0）
                        val id = intent.getLongExtra("id", 0L)
                        io {
                            when (sub.lowercase()) {
                                "stat", "env", "act", "refresh", "load", "rvmethods" ->
                                    LogX.i(com.lx.wxgroup.feature.MomentsAuto.probe(sub))
                                else ->
                                    LogX.i(com.lx.wxgroup.feature.MomentsExport.probe(sub, n, id))
                            }
                        }
                    }
                    // R25 朋友圈**后台同步**专用探针（定时刷新的底层，完全独立于 UI）
                    // --es sub stat = 句柄与计数；sync = 立刻投一次（force，绕过 disabled）
                    // 判据：`sub=stat` 的 `ready=` 必须为 true 且 `disabled=-`；
                    //       `sub=sync` 返回 `MSYNC OK scene=256 type=214` 才算投递成功。
                    //       `sub=sync` 返回 `MSYNC OK scene=256 type=214` 才算投递成功。
                    // ⚠️ 投递成功 ≠ 拉到新动态：朋友圈没新内容时也是 OK。
                    //    要确认「数据真的回来了」，看导出目录有没有新文件、
                    //    或 `op=moments sub=scan` 的行数有没有长。
                    "msync" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        io {
                            when (sub.lowercase()) {
                                "sync" -> LogX.i(
                                    "PROBE " + com.lx.wxgroup.core.MomentsSyncTrigger
                                        .syncNow(force = true)
                                )
                                // 挂临时钩子监听回包，证明「请求真发出去、服务端真回了」
                                // （`f()=true` 只证明入队成功，不代表网络上真走了一遭）
                                "watch" -> LogX.i(
                                    "PROBE " + com.lx.wxgroup.core.MomentsSyncTrigger.watch()
                                )
                                "unwatch" -> LogX.i(
                                    "PROBE " + com.lx.wxgroup.core.MomentsSyncTrigger.stopWatchText()
                                )
                                else -> LogX.i(
                                    "PROBE " + com.lx.wxgroup.core.MomentsSyncTrigger.stat()
                                )
                            }
                        }
                    }
                    // ---- 6.6 强制转发（ForceForward）----
                    // --es sub stat = 状态与计数；on|off = 运行时开关（真机反向对照用，
                    // 不写库不进设置，需求 6.6 明确不加开关）；dump = 最近一次聊天消息
                    // 菜单文案清单（认人判据取证）；pick = 跳过长按直接打开选择器自检。
                    "forward" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        val talker = intent.getStringExtra("talker") ?: ""
                        val v = intent.getStringExtra("val") ?: ""
                        if (sub.equals("fileb", ignoreCase = true)) {
                            // ⚠️ B 档探针会**复制文件 + 入网**，不能跑在主线程（会卡微信/ANR）
                            io {
                                LogX.i("FORWARD " + com.lx.wxgroup.feature.ForceForward.probe(
                                    sub, talker, v
                                ))
                            }
                        } else {
                            LogX.i(
                                "FORWARD " + com.lx.wxgroup.feature.ForceForward.probe(
                                    sub, talker, v
                                )
                            )
                        }
                    }
                    // ---- 6.5 群发（MassSendPage）：不依赖 UI 的驱动入口 ----
                    // --es sub stat(默认)|start|pause|resume|stop
                    // ⚠️ start **会真的发消息**（用当前 Kv 的 targets + last_text + interval）。
                    //    脚本侧自带三重闸门；本分支不做目标数限制（与 UI 按钮路径一致）。
                    //    与 UI 按钮共用 launchRun，所以跑的就是同一条链路。
                    "broadcast" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        LogX.i("MASSSEND " + com.lx.wxgroup.feature.MassSendPage.probe(sub))
                    }
                    // ---- S9 发送接口取证（SendProbe）----
                    // --es sub probe = 只读反射枚举（安全，先跑这个）：验证 qf4/o4、
                    //   hl0/r1、hl0/q1、hl0/q0 等类的运行时存在性 + 方法/字段签名。
                    // --es sub test --es val <wxid> = 真发一条测试消息（只在 probe
                    //   全绿且交叉验证后才用）。
                    "send" -> {
                        val sub = intent.getStringExtra("sub") ?: "probe"
                        val v = intent.getStringExtra("val")
                        com.lx.wxgroup.probe.SendProbe.command(sub, v)
                    }
                    // 防撤回调试：不打搅用户也能看清 message 表的 type / isSend 语义
                    // --es sub all = 不看撤回、直接列最近的普通消息；--ei n 12 = 条数
                    //
                    // ⚠️ 下面几个 op 都要读/写**微信的消息库**，而 BroadcastReceiver
                    // 跑在主线程 —— 直接在 onReceive 里干会卡住微信（ANR）。全部丢后台线程。
                    "ardump" -> {
                        val sub = intent.getStringExtra("sub") ?: ""
                        val n = intent.getIntExtra("n", 8)
                        io {
                            // 先打当前开关快照：用户报「开关改了没反应」时，
                            // 这是区分「开关没生效」和「生效了但逻辑没跑到」的第一手线索
                            LogX.i(com.lx.wxgroup.feature.AntiRevoke.currentConfigLine())
                            for (line in com.lx.wxgroup.feature.AntiRevoke.dumpRecent(
                                n, sub != "all"
                            )) LogX.i("ARDUMP $line")
                        }
                    }
                    // ⛔ **已废（R21d 方案 1）**：原来往微信 message 表插一条提示行来验证插入链路。
                    // 那条路会让微信闪退（负数 msgId 被 h9.convertFrom 拒绝），已彻底关闭。
                    // 保留这个 op 只为让老脚本不报「未知 op」，**恒返回 0 且不写库**。
                    "arins" -> {
                        val t = intent.getStringExtra("talker") ?: ""
                        val x = intent.getStringExtra("text") ?: "测试提示"
                        io {
                            val id = com.lx.wxgroup.feature.RevokeRescue.insertHint(t, x)
                            LogX.w("ARINS DISABLED (R21d 方案1) msgId=$id talker=${t.take(12)} text=${x.take(24)}")
                        }
                    }
                    // 删掉历史遗留的负数 msgId 行（**安全阀 + 自检**）。
                    // ⚠️ 这些行是旧版本写进微信库的，卸载模块也不会消失，
                    // 留着就会让微信**进那个会话就闪退**。启动自检会自动清一次，
                    // 这里留手动入口以防自检没跑到（比如库句柄一直没捕获）。
                    // 用法：--ei id -1 删单条；不带 id 则删全部（负 msgId 全是我们自己插的）
                    "ardel" -> {
                        // ⚠️ 不能用 getLongExtra 配 `--ei id N`：adb 的 --ei 存的是 Integer，
                        // 而 getLongExtra 遇到非 Long 会**静默返回默认值 0** ——
                        // 结果「删单条」变成「删全部」，白跑一轮还删错东西。
                        // 手动解析，三种类型都认。
                        val id = when (val raw = intent.extras?.get("id")) {
                            is Long -> raw
                            is Int -> raw.toLong()
                            is String -> raw.toLongOrNull() ?: 0L
                            else -> 0L
                        }
                        io { LogX.i("ARDEL " + com.lx.wxgroup.feature.RevokeRescue.deleteHints(id)) }
                    }
                    // ---- 防撤回·「已阻止撤回」角标 自诊断（R21d 方案 1）----
                    // 角标不出现时，按 stat 的 6 个数顺序看：
                    //   binds>0 → chat>0 → resolved≈chat → hits>0 → added>0，最后看 masked/verifyFail。
                    // ⚠️ **不许包 io { }**：dump/fake/unfake 都要读/改 View，离开主线程必抛
                    //   （BroadcastReceiver.onReceive 本来就在主线程，正好直接用）。
                    //   只有 stat 是纯读计数器，但也一并在主线程打，省得两套线程模型。
                    // 用法：
                    //   --es op hintbadge --es sub stat        （看计数器）
                    //   --es op hintbadge --es sub dump        （逐条列屏幕上的 msgId + 命没命中 + 落点）
                    //   --es op hintbadge --es sub fake  --es id <dump 里的 u= 值>   （人工造角标验样式）
                    //   --es op hintbadge --es sub unfake
                    "hintbadge" -> {
                        val sub = intent.getStringExtra("sub") ?: "stat"
                        when (sub) {
                            "stat" -> LogX.i(com.lx.wxgroup.feature.HintBadge.stat())
                            "dump" -> LogX.i(com.lx.wxgroup.feature.HintBadge.dump())
                            "fake" -> LogX.i(
                                com.lx.wxgroup.feature.HintBadge.fake(intent.getStringExtra("id").orEmpty())
                            )
                            "unfake" -> LogX.i(com.lx.wxgroup.feature.HintBadge.unfake())
                            else -> LogX.i("HINTBADGE unknown sub=$sub")
                        }
                    }
                    // 「隐藏撤回提示」自检：区分「条件没命中行」和「命中了但界面有缓存」
                    // --es talker <wxid> [--ei n 58]
                    "archeck" -> {
                        val t = intent.getStringExtra("talker") ?: ""
                        val n = intent.getIntExtra("n", 58)
                        io {
                            for (line in com.lx.wxgroup.feature.AntiRevoke.checkHide(t, n)) {
                                LogX.i("ARCHK $line")
                            }
                        }
                    }
                    // 查配置当前值。默认打印常用几个 key；
                    // --es key <k> 查单个（备份导入后断言"只覆盖了文件里有的项"用）
                    "kvget" -> {
                        val one = intent.getStringExtra("key")
                        val keys = if (!one.isNullOrBlank()) {
                            listOf(one)
                        } else {
                            listOf(
                                com.lx.wxgroup.data.Keys.CHAT_DND_ENABLED,
                                com.lx.wxgroup.data.Keys.CHAT_DND_START,
                                com.lx.wxgroup.data.Keys.CHAT_DND_END,
                                com.lx.wxgroup.data.Keys.CHAT_MUTE_AT_ENABLED,
                                com.lx.wxgroup.data.Keys.CHAT_AT_ALIASES,
                            )
                        }
                        for (k in keys) {
                            val known = com.lx.wxgroup.data.Prefs.spec(k) != null
                            LogX.i("PROBE kv $k = ${com.lx.wxgroup.data.Kv.getString(k)}${if (known) "" else " (未登记)"}")
                        }
                    }
                    // R60：只读打印「分组行长按菜单末项」当前文案（与菜单 UI 共用 GroupRowMenuLabels 映射）。
                    // 存在理由：真手长按菜单无法用 adb input 触发（会被当点击，R55 定案），
                    // 但纯文案改动需要真机确认「文案随 gconv 开关正确切换」。
                    // --es op menulabel
                    "menulabel" -> {
                        val on = runCatching {
                            com.lx.wxgroup.data.Kv.getBool(com.lx.wxgroup.data.Keys.GCONV_MODE)
                        }.getOrDefault(false)
                        LogX.i(
                            "MENULABEL gconv=$on " +
                                "item=${com.lx.wxgroup.feature.GroupRowMenuLabels.delete(on)} " +
                                "toast=${com.lx.wxgroup.feature.GroupRowMenuLabels.deleted(on)}"
                        )
                    }
                    // R57 取证：只读列出所有分组 + 成员数 + 前 4 个成员 wxid。
                    // 存在理由：分组行 2×2 拼图要求「成员 ≥4」，而成员数在 UI 上看不到
                    // （副标题只显示最后发信人）。没有这条探针只能靠猜「组里人不够」还是「代码没生效」。
                    // --es op groups
                    "groups" -> io {
                        val db = com.lx.wxgroup.data.GroupDb.current()
                        if (db == null) {
                            LogX.w("GROUPS no db —— 模块库还没打开（先让模块写一次配置）")
                            return@io
                        }
                        val gs = runCatching { db.listGroups() }.getOrElse { e ->
                            LogX.w("GROUPS listGroups fail ${e.javaClass.simpleName}")
                            return@io
                        }
                        LogX.i("GROUPS count=${gs.size}")
                        for (g in gs) {
                            val m = runCatching { db.memberWxids(g.id) }
                                .getOrDefault(emptySet())
                            LogX.i(
                                "GROUPS id=${g.id} name=${g.name} members=${m.size}" +
                                    " first=${m.take(4)}"
                            )
                        }
                    }
                    // wxid -> 昵称/备注（只读，取证里全是 wxid，必须翻成人能认的名字）
                    // --es op who --es val "wxid_a,wxid_b"
                    "who" -> {
                        val v = intent.getStringExtra("val").orEmpty()
                        io {
                            for (l in com.lx.wxgroup.core.ContactSqlSource.who(v.split(","))) {
                                LogX.i(l)
                            }
                        }
                    }
                    // ⭐ 通用只读 SQL 探针：--es op sql --es q "select …" [--ei n 60]
                    // 取样（sns.db）为例。加它是为了不再「一个取证维度 = 一次编译装包装重启」。
                    "sql" -> {
                        val q = intent.getStringExtra("q").orEmpty()
                        val n = intent.getIntExtra("n", 60)
                        io {
                            for (l in com.lx.wxgroup.feature.SnsGuard.runReadOnlySql(q, n)) {
                                LogX.i(l)
                            }
                        }
                    }
                    // R49 阶段二 · R-C 结构化写事件探针（第三个独立开关，默认关，全只读微信库）。
                    // --es op writeprobe --es sub stat|dump|reset|arm|disarm
                    // arm/disarm 只改模块自有 KV；stat/dump 的行级命中判定走只读 select。
                    "writeprobe" -> {
                        val sub = intent.getStringExtra("sub").orEmpty()
                        io {
                            for (l in com.lx.wxgroup.feature.SnsWriteProbe.export(sub)) {
                                LogX.i(l)
                            }
                        }
                    }
                    // 写前缀最小验证探针（只读 probe / 写 prefix / 还原 restore / 列备份 stat）
                    // --es op snsprefix --es sub probe|prefix|restore|stat --el id <snsId>
                    "snsprefix" -> {
                        val sub = intent.getStringExtra("sub").orEmpty()
                        val id = intent.getLongExtra("id", 0L)
                        io {
                            for (l in com.lx.wxgroup.feature.SnsPrefixProbe.run(sub, id)) {
                                LogX.i(l)
                            }
                        }
                    }
                    // 朋友圈视频解密探针（R45）
                    // --es op viddec --es sub api|dec|key|try --es arg "..." [--el off 0] [--el len 131072]
                    "viddec" -> {
                        val sub = intent.getStringExtra("sub").orEmpty()
                        val arg = intent.getStringExtra("arg").orEmpty()
                        val off = intent.getLongExtra("off", 0L)
                        val len = intent.getLongExtra("len", 131072L)
                        io {
                            for (l in com.lx.wxgroup.feature.SnsVideoDecProbe.run(sub, arg, off, len)) {
                                LogX.i(l)
                            }
                        }
                    }
                    // 自动加载原图：--es op hdimg --es sub stat
                    "hdimg" -> {
                        LogX.i(com.lx.wxgroup.feature.AutoHdImg.stat())
                    }
                    // R52 Pro lane A · MTG 只读账本（不写微信库、不改任何运行时状态、不碰 hdimg/AutoHdImg）
                    //   --es op mtg --es sub stat  = 打印 MediaTableGuard.stat() 原文（前缀 "MTG stat"）
                    //   --es op mtg --es sub reset = 只清账本，复位后回打一次 stat 便于核对归零
                    // ⛔ 独立 op 分支 + 显式 when(sub)：sub 拼错只落下面只读 else 的日志，
                    //    绝不会像 `snsg sub=srcfix` 的 sub2 拼错那样掉进 else->run() 写库分支
                    //    （tools/dev.py:24-27；docs/开发回路速查.md:456-461）。广播不投递时本分支不执行、模块静默。
                    "mtg" -> {
                        val sub = intent.getStringExtra("sub").orEmpty()
                        when (sub) {
                            "stat" -> LogX.i(com.lx.wxgroup.feature.MediaTableGuard.stat())
                            "reset" -> {
                                com.lx.wxgroup.feature.MediaTableGuard.resetLedger()
                                LogX.i(com.lx.wxgroup.feature.MediaTableGuard.stat())
                            }
                            // 兜底路径探针：`--es val <msgId>`，`0`/缺省 ⇒ 强制走 via=recent。
                            // ⚠️ 用 `--es` 不用 `--el`：`--el` 只收 signed long，且 `adb shell` 会二次解析。
                            "lookup" -> {
                                val raw = intent.getStringExtra("val").orEmpty()
                                val id = raw.trim().toLongOrNull() ?: 0L
                                // `--es tok <md5>` 可选：冷启后保护池为空时用它跑真实命中
                                val tok = intent.getStringExtra("tok")
                                LogX.i(com.lx.wxgroup.feature.MediaTableGuard.probeLookup(id, tok))
                            }
                            else -> LogX.i("MTG unknown sub=$sub")
                        }
                    }
                    // A13 探针 convtop / A7 探针 marktest 已用完，随 ConvTopProbe 一起删除：
                    // 结论已固化在 ConvLayout 与 MarkRead 的注释里。
                    // 滚动探针 listgeom/dragarm（ListGeomProbe + DragProbe）也已用完删除，
                    // 结论固化为 ScrollDock 与 ConvFilter「为什么不再需要尾部填充行」的注释。
                    else -> LogX.w("ENTRY PROBE unknown op=$op")
                }
                return
            }
            ACTION_PANEL -> {
                LogX.i("ENTRY PANEL open")
                withForeground(context) { Panel.open(MainPage) }
                return
            }
            ACTION -> Unit
            else -> return
        }
        val groupId = intent.getLongExtra(EXTRA_GROUP_ID, -1L)
        LogX.i("ENTRY received group=$groupId")
        withForeground(context) { open(groupId) }
    }

    /**
     * 微信在后台时没有前台 Activity，这时候弹 Dialog 会 BadTokenException，
     * 所以先把微信拉回前台，等 1.5s 再执行。
     */
    private fun withForeground(context: Context, block: () -> Unit) {
        if (HostContext.activity() != null) {
            block()
            return
        }
        LogX.i("ENTRY no foreground activity, bringing WeChat to front")
        runCatching {
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            launch?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
        }.onFailure { LogX.w("ENTRY relaunch failed: ${it.javaClass.simpleName}") }
        Handler(Looper.getMainLooper()).postDelayed({ block() }, RELAUNCH_DELAY_MS)
    }

    /**
     * M5 备份恢复的命令行入口。
     *
     * 验证脚本靠它跑（UI 上点导出拿不到绝对路径），以后要做定时自动备份也得走这里。
     */
    private fun backup(context: Context, op: String, intent: Intent) {
        val db = GroupDb.current()
        if (db == null) {
            LogX.w("ENTRY BACKUP db not ready")
            return
        }
        when (op) {
            "export" -> {
                val ctx = HostContext.app() ?: context
                val r = BackupIO.export(ctx, db)
                if (r == null) {
                    LogX.w("ENTRY BACKUP export failed: ${BackupIO.lastError}")
                } else {
                    LogX.i(
                        "ENTRY BACKUP export ok path=${r.file.absolutePath}" +
                            " groups=${r.groups} members=${r.members} settings=${r.settings}"
                    )
                }
            }
            "list" -> {
                val ctx = HostContext.app() ?: context
                val all = BackupIO.scan(ctx)
                LogX.i("ENTRY BACKUP list count=${all.size}")
                for (e in all) {
                    LogX.i(
                        "ENTRY BACKUP item ${e.file.absolutePath}" +
                            " groups=${e.snap.groupCount} members=${e.snap.memberCount}" +
                            " at=${e.snap.exportedAt}"
                    )
                }
            }
            "restore" -> {
                val path = intent.getStringExtra(EXTRA_FILE)
                if (path.isNullOrBlank()) {
                    LogX.w("ENTRY BACKUP restore needs --es file")
                    return
                }
                val res = BackupIO.readDetailed(File(path))
                val snap = res.snapshot
                if (snap == null) {
                    LogX.w("ENTRY BACKUP unreadable: $path reason=${res.error}")
                    return
                }
                val replace = intent.getBooleanExtra(EXTRA_REPLACE, false)
                val out = BackupFlow.restore(context, db, snap, replace)
                LogX.i(
                    "ENTRY BACKUP restore ok path=$path replace=$replace schema=${snap.schema}" +
                        " plan=${out.plan.summary()}" +
                        " groupsAdded=${out.stats.groupsAdded} membersAdded=${out.stats.membersAdded}" +
                        " membersSkipped=${out.stats.membersSkipped}" +
                        " settingsApplied=${out.stats.settingsApplied}" +
                        " reconcile=${out.reconcileOk}" +
                        " safety=${out.safetyNet?.absolutePath}"
                )
                GroupBar.refreshAll()
            }
            /**
             * dry-run 预览：读文件、算计划、打日志，**一个字节都不写库**。
             * 真机回路用它断言"将发生什么"，不用真恢复一遍看结果。
             *   --es op plan --es file <绝对路径> [--ez replace true]
             */
            "plan" -> {
                val path = intent.getStringExtra(EXTRA_FILE)
                if (path.isNullOrBlank()) {
                    LogX.w("ENTRY BACKUP plan needs --es file")
                    return
                }
                val res = BackupIO.readDetailed(File(path))
                val snap = res.snapshot
                if (snap == null) {
                    LogX.w("ENTRY BACKUP plan unreadable: $path reason=${res.error}")
                    return
                }
                val replace = intent.getBooleanExtra(EXTRA_REPLACE, false)
                val plan = BackupFlow.preview(db, snap, replace)
                LogX.i("ENTRY BACKUP plan path=$path ${BackupFlow.previewText(plan)}")
                LogX.i("ENTRY BACKUP plan detail ${plan.summary()}")
                for (a in plan.groups) {
                    LogX.i(
                        "ENTRY BACKUP plan group ${a.name} create=${a.create}" +
                            " pinned=${a.applyPinned} add=${a.add.size}" +
                            " skipped=${a.skipped.size} already=${a.already}"
                    )
                }
            }
            /**
             * 自检：导出 → 读回 → 比对 → 再合并导入一次。
             *
             * 一条 adb 就能验证整条备份链路（含配置段与幂等性），
             * 不用在 UI 上点来点去再 adb pull 文件看内容。
             */
            "selftest" -> {
                val ctx = HostContext.app() ?: context
                val r = BackupIO.export(ctx, db)
                if (r == null) {
                    LogX.w("ENTRY BACKUP selftest export failed: ${BackupIO.lastError}")
                    return
                }
                val res = BackupIO.readDetailed(r.file)
                val snap = res.snapshot
                if (snap == null) {
                    LogX.w("ENTRY BACKUP selftest read back failed: ${res.error}")
                    return
                }
                val consistent = snap.groupCount == r.groups &&
                    snap.memberCount == r.members &&
                    snap.settings.size == r.settings
                // 自己导出的文件再合并导回来，一条都不该新增 —— 幂等。
                // withSafetyNet=false：刚导出的那份就是现成的退路
                val out = BackupFlow.restore(ctx, db, snap, false, withSafetyNet = false)
                val idempotent = out.stats.groupsAdded == 0 && out.stats.membersAdded == 0
                LogX.i(
                    "ENTRY BACKUP selftest ${if (consistent && idempotent && out.reconcileOk) "PASS" else "FAIL"}" +
                        " file=${r.file.absolutePath} schema=${snap.schema}" +
                        " groups=${r.groups}/${snap.groupCount}" +
                        " members=${r.members}/${snap.memberCount}" +
                        " kv=${r.settings}/${snap.settings.size}" +
                        " reimport_added=${out.stats.groupsAdded}/${out.stats.membersAdded}" +
                        " membersSkipped=${out.stats.membersSkipped}" +
                        " settingsApplied=${out.stats.settingsApplied}" +
                        " reconcile=${out.reconcileOk}"
                )
            }
            "saf" -> {
                // SAF 链路诊断（只读，除 saf=launch 会真弹选择器）
                //   sub=saf                 → 打状态（装钩数/等待中/host activity 有没拿到）
                //   sub=saf sub2=launch     → 真发起一次 CREATE_DOCUMENT，验证能不能弹出来
                //   sub=saf sub2=cancel     → 清掉挂起回调
                val sub2 = intent.getStringExtra(EXTRA_SUB2)?.lowercase().orEmpty()
                val act = HostContext.activity()
                LogX.i(
                    "SAFR probe sub2=$sub2 ${ActivityResultRelay.stat()} " +
                        "hostActivity=${act?.javaClass?.simpleName ?: "null"}"
                )
                when (sub2) {
                    "launch" -> {
                        if (act == null) {
                            LogX.w("SAFR probe launch: hostActivity=null（微信不在前台，先切回微信）")
                        } else {
                            val it2 = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                                .apply {
                                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                                    type = "application/json"
                                    putExtra(
                                        android.content.Intent.EXTRA_TITLE,
                                        "wxgroup-saf-probe.json"
                                    )
                                }
                            val ok = ActivityResultRelay.launch(
                                com.lx.wxgroup.data.BackupSafLogic.REQ_EXPORT, it2
                            ) { code, result, uri ->
                                LogX.i("SAFR probe result code=$code result=$result uri=$uri")
                                // ⚠️ 探针要**真走一遍 exportToUri**，否则只验证了「选择器能弹 +
                                //    uri 能拿到」，没验证「能不能往 SAF uri 里写」。
                                //    上一次探针只打日志，结果是文件建出来了但 0 字节，看着像 bug。
                                if (code == com.lx.wxgroup.data.BackupSafLogic.REQ_EXPORT &&
                                    result == -1 && uri != null
                                ) {
                                    Thread {
                                        val r = runCatching {
                                            BackupIO.exportToUri(
                                                HostContext.app() ?: context, db, uri
                                            )
                                        }.getOrNull()
                                        LogX.i(
                                            "SAFR probe write ${if (r != null) "OK" else "FAIL"}" +
                                                " err=${BackupIO.lastError}" +
                                                " groups=${r?.groups} members=${r?.members}"
                                        )
                                    }.start()
                                }
                            }
                            LogX.i("SAFR probe launch returned=$ok")
                        }
                    }
                    "import" -> {
                        // 走 OPEN_DOCUMENT，验证「读」这一半（导出已单独验过）
                        if (act == null) {
                            LogX.w("SAFR probe import: hostActivity=null")
                        } else {
                            val it2 = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                                .apply {
                                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                                    type = "*/*"
                                }
                            val ok = ActivityResultRelay.launch(
                                com.lx.wxgroup.data.BackupSafLogic.REQ_IMPORT, it2
                            ) { code, result, uri ->
                                LogX.i("SAFR probe imb result code=$code result=$result uri=$uri")
                                if (result == -1 && uri != null) {
                                    val res = runCatching {
                                        BackupIO.readDetailedFromUri(
                                            HostContext.app() ?: context, uri
                                        )
                                    }.getOrNull()
                                    val snap = res?.snapshot
                                    LogX.i(
                                        "SAFR probe read ${if (snap != null) "OK" else "FAIL"}" +
                                            " err=${res?.error ?: BackupIO.lastError}" +
                                            " groups=${snap?.groupCount} members=${snap?.memberCount}" +
                                            " settings=${snap?.settings?.size} schema=${snap?.schema}"
                                    )
                                }
                            }
                            LogX.i("SAFR probe import returned=$ok")
                        }
                    }
                    "cancel" -> ActivityResultRelay.cancel()
                    else -> Unit
                }
            }
            else -> LogX.w("ENTRY BACKUP unknown op=$op")
        }
    }

    private fun open(groupId: Long) {
        if (groupId <= 0) {
            GroupManager.show()
            return
        }
        val db = GroupDb.current()
        val name = db?.listGroups()?.firstOrNull { it.id == groupId }?.name ?: "分组#$groupId"
        // M3：带 group_id 打开的是独立分组页（成员列表），不再是 M2-C 的成员管理页
        GroupDetailPage.open(HostContext.activity(), groupId, name)
    }
}
