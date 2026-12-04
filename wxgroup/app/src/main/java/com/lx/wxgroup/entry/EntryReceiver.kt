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

    /** M5：备份与恢复。--es op export|list|restore|plan|selftest [--es file 绝对路径] [--ez replace true] */
    const val ACTION_BACKUP = "com.lx.wxgroup.action.BACKUP"
    const val EXTRA_OP = "op"
    const val EXTRA_FILE = "file"
    const val EXTRA_REPLACE = "replace"

    /**
     * 二级子命令。备份的 `saf` 分支用它区分动作（launch|import|cancel），
     * 统一读这个名字，避免再造一个。
     */
    const val EXTRA_SUB2 = "sub2"

    /** Context.RECEIVER_EXPORTED 的值，写成字面量是为了兼容低版本（见注释 2） */
    private const val FLAG_EXPORTED = 2

    private const val RELAUNCH_DELAY_MS = 1500L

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
