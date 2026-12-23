package com.wangzan101.mika.ui

import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import androidx.compose.ui.res.pluralStringResource
import com.wangzan101.mika.task.ReminderRun
import com.wangzan101.mika.task.ReminderVoice
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置 › 提醒播报。
 *
 * 原来这些开关只在「定时任务」页；自检提示「去把提醒播报设为允许打扰」时，
 * 用户根本找不到入口。这里把语音开关、允许打扰、频道设置和各项播报参数集中到设置页。
 */
@Composable
fun ReminderVoiceSettingsScreen(
  onFix: (Fix) -> Unit,
  onBack: () -> Unit,
) {
  val context = LocalContext.current
  var enabled by remember { mutableStateOf(ReminderVoice.enabled(context)) }
  var bypass by remember { mutableStateOf(ReminderVoice.bypassDnd(context)) }
  var pendingDnd by rememberSaveable { mutableStateOf(false) }
  var ringtone by remember { mutableStateOf(ReminderVoice.ringtoneUri(context)) }
  var pickingRingtone by remember { mutableStateOf(false) }
  var tuning by remember { mutableStateOf<String?>(null) }
  var chimeSeconds by remember { mutableIntStateOf(ReminderVoice.chimeSeconds(context)) }
  var gapSeconds by remember { mutableIntStateOf(ReminderVoice.gapSeconds(context)) }
  var rounds by remember { mutableIntStateOf(ReminderVoice.rounds(context)) }
  var followUpMinutes by remember { mutableIntStateOf(ReminderVoice.followUpMinutes(context)) }
  var ackOnUnlock by remember { mutableStateOf(ReminderVoice.ackOnUnlock(context)) }
  var showingHistory by remember { mutableStateOf(false) }

  LifecycleResumeEffect(Unit) {
    if (pendingDnd && ReminderVoice.dndAccessGranted(context)) {
      ReminderVoice.setBypassDnd(context, true)
      pendingDnd = false
    }
    bypass = ReminderVoice.bypassDnd(context)
    onPauseOrDispose {}
  }

  val ringtoneLabel = remember(ringtone) {
    when (ringtone) {
      null -> tr(R.string.plans_ringtone_follow)
      ReminderVoice.SILENT -> tr(R.string.plans_ringtone_silent)
      else -> runCatching {
        RingtoneManager.getRingtone(context, Uri.parse(ringtone))?.getTitle(context)
      }.getOrNull() ?: tr(R.string.plans_ringtone_follow)
    }
  }
  val lastReminderText = remember {
    val last = ReminderRun.last(context)
    when {
      last == null -> tr(R.string.plans_last_none)
          last.acked -> trPlural(R.plurals.plans_last_acked, last.rounds, reminderTime(last.at), last.rounds)
          else -> trPlural(R.plurals.plans_last_unacked, last.rounds, reminderTime(last.at), last.rounds)
    }
  }

  PageScaffold(stringResource(R.string.reminder_voice_channel), onBack) {
    GroupLabel(stringResource(R.string.reminder_voice_channel))
    GroupCard {
      ListRow(
        MikaIcons.Mic,
        stringResource(R.string.plans_voice_title),
        stringResource(R.string.plans_voice_sub),
        first = true,
        onClick = {
          enabled = !enabled
          ReminderVoice.setEnabled(context, enabled)
        },
      ) {
        MikaSwitch(enabled, {
          enabled = it
          ReminderVoice.setEnabled(context, it)
        }, Modifier)
      }
      ListRow(
        MikaIcons.Bell,
        stringResource(R.string.reminder_voice_bypass_title),
        stringResource(R.string.reminder_voice_bypass_sub),
        onClick = {
          if (!ReminderVoice.dndAccessGranted(context)) {
            pendingDnd = true
            runCatching {
              context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }
          } else {
            ReminderVoice.setBypassDnd(context, !bypass)
            bypass = ReminderVoice.bypassDnd(context)
          }
        },
      ) {
        RowValue(
          if (bypass) stringResource(R.string.status_state_on) else stringResource(R.string.status_state_off),
          if (bypass) ValueTone.Ok else ValueTone.Plain,
        )
        RowChevron()
      }
      ListRow(
        MikaIcons.Bell,
        stringResource(R.string.reminder_voice_channel_settings),
        stringResource(R.string.reminder_voice_channel_settings_sub),
        onClick = { onFix(Fix.OpenReminderVoiceChannel) },
      ) {
        RowChevron()
      }
    }

    GroupLabel(stringResource(R.string.plans_ringtone_title))
    GroupCard {
      ListRow(
        MikaIcons.Sound,
        stringResource(R.string.plans_ringtone_title),
        ringtoneLabel,
        first = true,
        onClick = { pickingRingtone = true },
      ) { RowChevron() }
      ListRow(
        MikaIcons.Clock,
        stringResource(R.string.plans_tuning_chime),
        stringResource(R.string.plans_seconds, chimeSeconds),
        onClick = { tuning = "chime" },
      ) { RowChevron() }
      ListRow(
        MikaIcons.Clock,
        stringResource(R.string.plans_tuning_gap),
        stringResource(R.string.plans_seconds, gapSeconds),
        onClick = { tuning = "gap" },
      ) { RowChevron() }
      ListRow(
        MikaIcons.Clock,
        stringResource(R.string.plans_tuning_rounds),
          pluralStringResource(R.plurals.plans_rounds, rounds, rounds),
        onClick = { tuning = "rounds" },
      ) { RowChevron() }
      ListRow(
        MikaIcons.Clock,
        stringResource(R.string.plans_ack_unlock_title),
        stringResource(R.string.plans_ack_unlock_sub),
        onClick = {
          ackOnUnlock = !ackOnUnlock
          ReminderVoice.setAckOnUnlock(context, ackOnUnlock)
        },
      ) {
        MikaSwitch(ackOnUnlock, {
          ackOnUnlock = it
          ReminderVoice.setAckOnUnlock(context, it)
        }, Modifier)
      }
      ListRow(
        MikaIcons.Clock,
        stringResource(R.string.plans_followup_title),
        if (followUpMinutes <= 0) stringResource(R.string.plans_followup_off)
        else stringResource(R.string.plans_minutes, followUpMinutes),
        onClick = { tuning = "followup" },
      ) { RowChevron() }
      ListRow(
        MikaIcons.Clock,
        stringResource(R.string.plans_last_title),
        lastReminderText,
        onClick = { showingHistory = true },
      ) { RowChevron() }
    }
  }

  if (pickingRingtone) {
    val options = remember {
      val list = mutableListOf<Pair<String, String?>>(
        tr(R.string.plans_ringtone_follow) to null,
        tr(R.string.plans_ringtone_silent) to ReminderVoice.SILENT,
      )
      val seen = mutableSetOf<String>()
      for (type in intArrayOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE)) {
        val manager = RingtoneManager(context).apply { setType(type) }
        val cursor = manager.cursor
        while (cursor.moveToNext()) {
          val uri = manager.getRingtoneUri(cursor.position)?.toString() ?: continue
          if (!seen.add(uri)) continue
          val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX) ?: continue
          list += title to uri
        }
        cursor.close()
      }
      list.take(24)
    }
    MikaDialog(
      onDismissRequest = { pickingRingtone = false },
      title = { Text(tr(R.string.plans_ringtone_pick)) },
      text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
          options.forEachIndexed { i, option ->
            ListRow(null, option.first, first = i == 0, onClick = {
              ringtone = option.second
              ReminderVoice.setRingtoneUri(context, option.second)
              pickingRingtone = false
            }) {}
          }
        }
      },
    )
  }

  tuning?.let { which ->
    val options = when (which) {
      "chime" -> listOf(5, 10, 15, 30)
      "gap" -> listOf(20, 30, 60, 120)
      "followup" -> listOf(0, 5, 10, 15, 30)
      else -> listOf(1, 2, 3, 5)
    }
    val current = when (which) {
      "chime" -> chimeSeconds
      "gap" -> gapSeconds
      "followup" -> followUpMinutes
      else -> rounds
    }
    MikaDialog(
      onDismissRequest = { tuning = null },
      title = {
        Text(
          when (which) {
            "chime" -> tr(R.string.plans_tuning_chime)
            "gap" -> tr(R.string.plans_tuning_gap)
            "followup" -> tr(R.string.plans_followup_title)
            else -> tr(R.string.plans_tuning_rounds)
          },
        )
      },
      text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          options.forEachIndexed { i, value ->
            val label = when (which) {
              "rounds" -> trPlural(R.plurals.plans_rounds, value, value)
              "followup" -> if (value == 0) tr(R.string.plans_followup_off) else tr(R.string.plans_minutes, value)
              else -> tr(R.string.plans_seconds, value)
            }
            ListRow(
              null,
              if (value == current) "✓ " + label else label,
              first = i == 0,
              onClick = {
                when (which) {
                  "chime" -> { chimeSeconds = value; ReminderVoice.setChimeSeconds(context, value) }
                  "gap" -> { gapSeconds = value; ReminderVoice.setGapSeconds(context, value) }
                  "followup" -> { followUpMinutes = value; ReminderVoice.setFollowUpMinutes(context, value) }
                  else -> { rounds = value; ReminderVoice.setRounds(context, value) }
                }
                tuning = null
              },
            ) {}
          }
        }
      },
    )
  }

  if (showingHistory) {
    val items = ReminderRun.history(context, limit = 20)
    MikaDialog(
      onDismissRequest = { showingHistory = false },
      title = { Text(tr(R.string.plans_history_title)) },
      text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
          if (items.isEmpty()) {
            Text(tr(R.string.plans_last_none))
          }
          items.forEachIndexed { i, item ->
            ListRow(
              null,
              reminderTime(item.at) + "  " +
            if (item.acked) trPlural(R.plurals.plans_history_acked, item.rounds, item.rounds)
            else trPlural(R.plurals.plans_history_unacked, item.rounds, item.rounds),
              item.text,
              first = i == 0,
            ) {}
          }
        }
      },
    )
  }
}

private fun reminderTime(at: Long): String =
  SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(at))
