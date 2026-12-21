package com.wangzan101.mika.task

import com.wangzan101.mika.compat.AndroidCompat

import com.wangzan101.mika.i18n.tr
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.ui.MainActivity
import com.wangzan101.mika.core.trigger.Scheduled
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerEngine
import com.wangzan101.mika.core.trigger.ConditionOutcome
import com.wangzan101.mika.core.trigger.TriggerSnapshot
import com.wangzan101.mika.core.trigger.TriggerWindowState
import com.wangzan101.mika.core.trigger.rescheduledTo
import com.wangzan101.mika.core.trigger.EditedSchedule
import com.wangzan101.mika.core.trigger.afterCheck
import com.wangzan101.mika.core.trigger.conditionCheckGoal
import com.wangzan101.mika.core.trigger.revertFire
import com.wangzan101.mika.settings.FeatureFlags
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 安卓闹钟的薄壳；时间与去重由持久化 TriggerStore 决定，闹钟广播可以重复来。 */
object TriggerRuntime {
    private var recovered = false
    /** 存下并布置闹钟;系统没准许准时闹钟(到点可能不准时或起不来)时引导用户去开一次,结果里照实说有没有提示到。 */
    @Synchronized fun schedule(context: Context, definition: TriggerDefinition, replaceExisting: Boolean = false): Scheduled {
        val store = store(context)
        if (replaceExisting) check(store.edit(definition)) { tr(R.string.trigger_deleted) }
        else store.upsert(definition)
        engine(context, store).rearm(System.currentTimeMillis())
        val granted = canScheduleExactly(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // 只有通知真的发出去了才算提示过;没发出去下次再试
        val notified = ExactAlarmGuide.shouldPrompt(granted, prefs.getBoolean(PROMPTED, false)) && promptExactAlarm(context)
        if (notified) prefs.edit().putBoolean(PROMPTED, true).apply()
        return Scheduled(granted, notified)
    }

    /** 模型编辑仍限本对话；在同一锁内复核后保存，不能把已删除或换了归属的计划写回来。 */
    @Synchronized fun edit(context: Context, threadId: String, id: String,
        change: (TriggerDefinition) -> TriggerDefinition): EditedSchedule? {
        val current = store(context).get(id)?.takeIf { it.threadId == threadId } ?: return null
        val plan = change(current)
        if (plan.id != id || plan.threadId != threadId) return null
        return EditedSchedule(plan, schedule(context, plan, replaceExisting = true))
    }

    /** 系统的「闹钟和提醒」授权页(安卓 12 起)。 */
    fun exactAlarmSettings(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 第一次没有权限就建了定时任务:发一条通知,点开就是授权页(任务在后台跑,不直接跳页面)。返回通知有没有发出去。 */
    private fun promptExactAlarm(context: Context): Boolean {
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (!notifications.areNotificationsEnabled()) return false
        TaskService.ensureChannels(context)
        val open = PendingIntent.getActivity(context, PROMPTED.hashCode(), exactAlarmSettings(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return runCatching { notifications.notify(PROMPTED.hashCode(), Notification.Builder(context, TaskService.CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(ExactAlarmGuide.TITLE)
            .setContentText(ExactAlarmGuide.BODY).setStyle(Notification.BigTextStyle().bigText(ExactAlarmGuide.BODY))
            .setContentIntent(open).setAutoCancel(true).build()) }
            .onFailure { Log.w("MikaTrigger", "exact alarm prompt failed", it) }.isSuccess
    }

    @Synchronized fun rearm(context: Context) {
        if (FeatureFlags.get(context).quitRequested()) arm(context, null)
        else engine(context, store(context)).rearm(System.currentTimeMillis())
    }

    /** 完全退出时只撤系统闹钟,不改计划与待处理账本;下次打开 App 由 [rearm] 接着排。 */
    @Synchronized fun suspendAlarms(context: Context) = arm(context, null)

    @Synchronized fun fire(context: Context) {
        // 已发出的广播可能晚于退出到达:不要认领时段,也不要发提醒,重新打开后仍可按原账本恢复
        if (FeatureFlags.get(context).quitRequested()) {
            arm(context, null)
            return
        }
        val now = System.currentTimeMillis()
        ReminderLog.append(context, "fire at=" + now)
        engine(context, store(context)).fire(now)
    }

    /** 设备时区变化后,跟随旧设备时区的当地时间计划重算到新时区;显式钉了其他时区的不动。没有基线(首次使用)就只记下当前时区。 */
    @Synchronized fun syncTimeZone(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = ZoneId.systemDefault().id
        val previous = prefs.getString(KEY_DEVICE_ZONE, null)
        prefs.edit().putString(KEY_DEVICE_ZONE, current).apply()
        if (previous == null || previous == current) return
        engine(context, store(context)).rezone(System.currentTimeMillis(), previous, ZoneId.of(current))
    }

    @Synchronized fun delivered(context: Context, key: String) {
        val store = store(context)
        store.mark(key, TriggerWindowState.Delivered)
        store.retireDeliveredOneShots()
        engine(context, store).rearm(System.currentTimeMillis())
    }

    @Synchronized fun actionFailed(context: Context, key: String, reason: String) {
        val store = store(context)
        val window = store.windows().firstOrNull { it.key == key } ?: return
        // 任务失败也要有交代:这条计划本来就是提醒的话,改用提醒播报兜底,
        // 而不是干脆标成「没成功」——用户要的是被叫醒,不是看日志。
        val trigger = store.get(window.triggerId)
        val reminder = trigger?.reminderText?.takeIf { it.isNotBlank() }
        if (reminder != null) {
            runCatching { ReminderVoice.speak(context, reminder) }
            ReminderLog.append(context, "task failed, fell back to reminder: " + reason.take(80))
            store.mark(key, TriggerWindowState.Delivered, "任务失败,已按提醒兜底")
            store.retireDeliveredOneShots()
            engine(context, store).rearm(System.currentTimeMillis())
            return
        }
        store.mark(key, TriggerWindowState.Failed, reason.take(160))
        engine(context, store).rearm(System.currentTimeMillis())
    }

    @Synchronized fun interrupted(context: Context, key: String, reason: String) {
        val store = store(context)
        if (!store.mark(key, TriggerWindowState.Unknown, reason)) return
        store.windows().firstOrNull { it.key == key }?.let { window ->
            store.get(window.triggerId)?.let { trigger ->
                if (!hasSavedResult(context, key)) runCatching { reportUncertain(context, trigger, key) }
                    .onFailure { Log.w("MikaTrigger", "could not report interrupted task", it) }
            }
        }
        engine(context, store).rearm(System.currentTimeMillis())
    }

    @Synchronized fun checked(context: Context, key: String, goal: String, threadId: String, outcome: ConditionOutcome) {
        val store = store(context)
        val window = store.windows().firstOrNull { it.key == key && it.state == TriggerWindowState.Dispatched } ?: return
        if (outcome is ConditionOutcome.Error) {
            store.mark(window.key, TriggerWindowState.Failed, outcome.reason)
            return
        }
        outcome as ConditionOutcome.Checked
        val trigger = store.get(window.triggerId) ?: return
        val decision = trigger.afterCheck(outcome, System.currentTimeMillis(), slotMs = window.dueAtMs)
        store.upsert(decision.next)
        if (!decision.fire) {
            store.mark(window.key, TriggerWindowState.Skipped, decision.reason)
            return
        }
        store.mark(window.key, TriggerWindowState.ActionDispatched)
        try { TaskService.startTrigger(context, goal, threadId, key, null, null) }
        catch (e: Exception) { reportStartFailure(context, store, trigger, window.key, e, before = trigger) }
    }

    @Synchronized fun list(context: Context): List<TriggerDefinition> = store(context).all()

    fun canScheduleExactly(context: Context): Boolean = AndroidCompat.canScheduleExactAlarms(context)

    @Synchronized fun snapshot(context: Context): TriggerSnapshot = store(context).let {
        TriggerSnapshot(it.all(), it.windows())
    }

    /** 暂停或恢复;改不了(没有这个计划、恢复跑过的一次性计划)时返回 false,见 [TriggerEngine.setEnabled]。 */
    @Synchronized fun setEnabled(context: Context, id: String, enabled: Boolean): Boolean =
        store(context).let { engine(context, it).setEnabled(id, enabled, System.currentTimeMillis()) }

    @Synchronized fun remove(context: Context, id: String) {
        val store = store(context)
        store.remove(id)
        engine(context, store).rearm(System.currentTimeMillis())
    }

    @Synchronized fun reschedule(context: Context, id: String, nextAtMs: Long) {
        val store = store(context)
        store.get(id)?.let { trigger ->
            store.upsert(trigger.rescheduledTo(nextAtMs))
        }
        engine(context, store).rearm(System.currentTimeMillis())
    }

    /**
     * 跳过下一次:把这条计划的下一次时间推到它本该的下一次之后,并把原时段记为「已检查」。
     *
     * 用途:早上出门那条今天不想响,不必整个关掉再打开。一次性计划没有「下一次」,
     * 跳过就等于停用它,由调用方决定要不要提示。
     */
    @Synchronized fun skipNext(context: Context, id: String): Long? {
        val store = store(context)
        val trigger = store.get(id) ?: return null
        val after = trigger.nextAtMs
        val next: Long? = when {
            trigger.calendarTime != null -> runCatching {
                com.wangzan101.mika.core.trigger.nextCalendarAt(
                    trigger.calendarClocks(),
                    trigger.calendarZone ?: java.time.ZoneId.systemDefault().id,
                    trigger.calendarDays,
                    after,
                )
            }.getOrNull()
            else -> trigger.intervalMs?.let { after + it }
        }
        // 一次性计划:跳过等于停用,下次不会自己再来
        if (next == null) {
            store.upsert(trigger.copy(enabled = false))
            engine(context, store).rearm(System.currentTimeMillis())
            return -1L
        }
        store.windows()
            .firstOrNull { it.triggerId == id && it.dueAtMs == after }
            ?.let { store.mark(it.key, TriggerWindowState.Skipped) }
        store.upsert(trigger.rescheduledTo(next))
        engine(context, store).rearm(System.currentTimeMillis())
        ReminderLog.append(context, "skip next: $id $after -> $next")
        return next
    }

    @Synchronized fun runNow(context: Context, id: String) {
        val store = store(context)
        val trigger = store.get(id) ?: error(tr(R.string.trigger_deleted))
        val window = store.claimNow(id, System.currentTimeMillis()) ?: error(tr(R.string.trigger_busy))
        try {
            val live = freshThreadOf(context, store, trigger)
            if (live.reminderText != null) deliverReminder(context, store, live, window.key)
            else TaskService.startTrigger(context, live.goal, live.threadId, window.key,
                live.conditionCheckGoal(ZoneId.systemDefault()), live.conditionGoal)
            store.mark(window.key, TriggerWindowState.Dispatched)
        } catch (e: Exception) {
            reportStartFailure(context, store, trigger, window.key, e)
            throw e
        } finally {
            engine(context, store).rearm(System.currentTimeMillis())
        }
    }

    /**
     * 要跑这一趟用的对话 id。
     *
     * [TriggerDefinition.freshThread] 开着（默认）就新开一个对话并把计划的 threadId 挪过去——
     * 这样「看对话」永远打开最近一次运行，而不是越攒越长的旧对话。提醒类不启动模型，直接原样返回。
     */
    private fun freshThreadOf(context: Context, store: FileTriggerStore, trigger: TriggerDefinition): TriggerDefinition {
        if (!trigger.freshThread || trigger.reminderText != null) return trigger
        val id = runCatching { ConversationStore.shared(context).newConversation() }.getOrNull()
            ?: return trigger
        val moved = trigger.copy(threadId = id)
        store.edit(moved)
        return moved
    }

    private fun store(context: Context): FileTriggerStore {
        val store = FileTriggerStore(File(context.filesDir, "triggers-v3.json"))
        if (!recovered) {
            store.windows().filter { it.state in setOf(TriggerWindowState.Claimed,
                TriggerWindowState.Dispatched, TriggerWindowState.ActionDispatched) }.forEach {
                val trigger = store.get(it.triggerId)
                if (trigger?.reminderText != null) {
                    runCatching { deliverReminder(context, store, trigger, it.key) }
                        .onFailure { error -> store.mark(it.key, TriggerWindowState.Unknown, error::class.simpleName) }
                } else {
                    store.mark(it.key, TriggerWindowState.Unknown, "process restarted before result was confirmed")
                    if (trigger != null && !hasSavedResult(context, it.key))
                        runCatching { reportUncertain(context, trigger, it.key) }
                            .onFailure { error -> Log.w("MikaTrigger", "could not report recovered task", error) }
                }
            }
            recovered = true
        }
        return store
    }

    private fun engine(context: Context, store: FileTriggerStore) = TriggerEngine(store,
        { at -> arm(context, at) }, isIdle = { !((context.applicationContext as MikaApp).taskState.busy.value) }) { trigger, window ->
            val live = freshThreadOf(context, store, trigger)
            if (live.reminderText != null) deliverReminder(context, store, live, window.key)
            else try { TaskService.startTrigger(context, live.goal, live.threadId, window.key,
                    live.conditionCheckGoal(ZoneId.systemDefault()), live.conditionGoal) }
                catch (e: Exception) { reportStartFailure(context, store, live, window.key, e); throw e }
        }

    private fun deliverReminder(context: Context, store: FileTriggerStore, trigger: TriggerDefinition, key: String) {
        val text = trigger.reminderText ?: return
        val conversations = ConversationStore.shared(context)
        val runId = "reminder:$key"
        if (conversations.turns(trigger.threadId).none { it.runId == runId }) {
            conversations.append(trigger.threadId, Turn(trigger.goal, text, "succeeded", runId = runId))
        }
        val qr = if (trigger.id == DefaultReminders.AUTHOR_ID || text.contains("联系作者")) R.drawable.author_qr else null
        notifyLocal(context, trigger.threadId, key, tr(R.string.trigger_reminder), text, qr)
        // 仅提醒也要念出来:默认用火山实时语音(和通话同一个音色),失败退回系统 TTS
        if (ReminderVoice.enabled(context)) ReminderVoice.speak(context, text)
        store.mark(key, TriggerWindowState.Delivered)
        store.retireDeliveredOneShots()
    }

    private fun reportStartFailure(context: Context, store: FileTriggerStore, trigger: TriggerDefinition,
        key: String, error: Exception, before: TriggerDefinition? = null) {
        val message = tr(R.string.trigger_not_started_body)
        Log.w("MikaTrigger", "scheduled task could not start", error)
        store.mark(key, TriggerWindowState.Failed, tr(R.string.trigger_start_failed))
        if (before != null) store.get(trigger.id)?.let { store.upsert(it.revertFire(before)) }
        val conversations = ConversationStore.shared(context)
        val runId = "schedule-failed:$key"
        if (conversations.turns(trigger.threadId).none { it.runId == runId }) {
            conversations.append(trigger.threadId, Turn(trigger.goal, message, "failed", runId = runId))
        }
        notifyLocal(context, trigger.threadId, key, tr(R.string.trigger_not_started), message)
    }

    /** windowKey 形如 "计划id:计划时间"，取 id 找计划，再解析它声明的判据。 */
    fun criteriaFor(context: Context, windowKey: String): com.wangzan101.mika.core.macro.Criteria? {
        val id = windowKey.substringBefore(':')
        val plan = runCatching { store(context).get(id) }.getOrNull() ?: return null
        return com.wangzan101.mika.core.macro.CriteriaDsl.parse(plan.criteria)
    }

    private fun hasSavedResult(context: Context, key: String): Boolean =
        FileRunStateStore(File(context.filesDir, "runs-v3.json")).all().any {
            it.triggerWindowKey == key && it.reply != null
        }

    private fun reportUncertain(context: Context, trigger: TriggerDefinition, key: String) {
        val message = tr(R.string.trigger_interrupted_body)
        val conversations = ConversationStore.shared(context)
        val runId = "schedule-uncertain:$key"
        if (conversations.turns(trigger.threadId).none { it.runId == runId }) {
            conversations.append(trigger.threadId, Turn(trigger.goal, message, "unverified", runId = runId))
        }
        notifyLocal(context, trigger.threadId, key, tr(R.string.trigger_unconfirmed), message)
    }

    private fun notifyLocal(
        context: Context,
        threadId: String,
        key: String,
        title: String,
        text: String,
        imageRes: Int? = null,
    ) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        TaskService.ensureChannels(context)
        val open = PendingIntent.getActivity(context, key.hashCode(),
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, threadId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (notifications.areNotificationsEnabled()) {
            val qrIntent = PendingIntent.getActivity(
                context,
                key.hashCode() xor 0x5A5A,
                Intent(context, AuthorQrActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            runCatching {
                val builder = Notification.Builder(context, TaskService.CHANNEL_RESULT)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(title)
                .setContentText(text).setContentIntent(open).setAutoCancel(true)
                .applyScheduledQuietHours(context)
                val bitmap = imageRes?.let {
                    BitmapFactory.decodeResource(
                        context.resources, it,
                        BitmapFactory.Options().apply {
                            inSampleSize = 2
                            inPreferredConfig = Bitmap.Config.RGB_565
                        },
                    )?.let { decoded ->
                        // 通知 Binder 有大小限制；这里只放一张小图，完整二维码由“查看二维码”打开。
                        val width = 360
                        Bitmap.createScaledBitmap(
                            decoded, width,
                            (decoded.height * width / decoded.width).coerceAtLeast(1),
                            true,
                        )
                    }
                }
                if (bitmap != null) {
                    builder.setStyle(
                        Notification.BigPictureStyle()
                            .bigPicture(bitmap)
                            .setBigContentTitle(title)
                            .setSummaryText(text),
                    )
                    builder.addAction(
                        Notification.Action.Builder(
                            Icon.createWithResource(context, R.drawable.ic_notification),
                            "查看二维码",
                            qrIntent,
                        ).build(),
                    )
                } else {
                    builder.setStyle(Notification.BigTextStyle().bigText(text))
                }
                notifications.notify(key.hashCode(), builder.build())
            }
                .onFailure { Log.w("MikaTrigger", "reminder notification failed", it) }
        }
    }

    private fun arm(context: Context, atMs: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = Intent(context, TriggerAlarmReceiver::class.java).setAction(ACTION)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        alarms.cancel(pending)
        val at = atMs?.takeUnless { FeatureFlags.get(context).quitRequested() }
        if (at != null) {
            if (canScheduleExactly(context)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    private const val ACTION = "com.wangzan101.mika.task.TRIGGER_ALARM"
    private const val PREFS = "triggers"
    private const val PROMPTED = "exact_alarm_prompted"
    private const val KEY_DEVICE_ZONE = "device_timezone"
}

/** 准时闹钟权限的引导:没开时只主动提醒一次,之后在定时任务页一直写明。 */
object ExactAlarmGuide {
    val TITLE: String get() = tr(R.string.trigger_alarm_title)
    val BODY: String get() = tr(R.string.trigger_alarm_body)

    fun shouldPrompt(granted: Boolean, prompted: Boolean): Boolean = !granted && !prompted
}

class TriggerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "com.wangzan101.mika.task.TRIGGER_ALARM") return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { TriggerRuntime.fire(context.applicationContext) }
            catch (e: Exception) { Log.e("MikaTrigger", "alarm dispatch failed", e) }
            finally { pending.finish() }
        }
    }
}
