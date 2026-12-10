package com.wangzan101.mika.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 技能模型（只读）：把电脑上技能导出的 roles 表原样显示出来。
 *
 * 为什么要这块：ACS 自己的「AI 引擎」是**全局**的——按用途（主模型/看图/轻量…）选模型，
 * 技能没有自己的模型层级。而电脑上的技能（如 xin-liuhe-jineng）支持
 * 「按角色选模型 + 继承 + 可关掉」。这块只做展示，**不改 ACS 的任何调用行为**。
 *
 * 三个坑（2026-12-06 修）：
 * 1. 页面原来用 `remember` 缓存快照 → 文件补进来后仍显示「还没有技能模型表」，必须杀进程才刷新。
 *    现在：进入页面读一次 + **回到前台(ON_RESUME)自动重读** + 「重新读取」按钮。
 * 2. 只认 `getExternalFilesDir`。现在按顺序找三处：外部 files/、内部 filesDir/、以及
 *    用户可能直接丢进沙箱技能目录的那份。
 * 3. 空状态不说清"文件在哪、多大、什么时候改的"，排查无从下手。
 *    现在列出候选路径 + 每个路径的状态（存在/不存在 + 大小 + 修改时间）。
 */
internal object SkillModelsFile {
    const val NAME = "skill-models.json"

    data class RoleRow(val role: String, val configured: String, val resolved: String, val status: String)

    data class Entry(val name: String, val display: String, val roles: List<RoleRow>)

    /** 一个候选路径的状态。 */
    data class Candidate(val path: String, val exists: Boolean, val bytes: Long, val mtime: String)

    data class Snapshot(
        val updated: String,
        val entries: List<Entry>,
        val used: String,
        val candidates: List<Candidate>,
        val error: String,
    )

    /** 按优先级列出可能存放这张表的路径。 */
    fun candidates(context: android.content.Context): List<File> {
        val out = mutableListOf<File>()
        context.getExternalFilesDir(null)?.let { out += File(it, NAME) }
        out += File(context.filesDir, NAME)
        // 沙箱技能目录（如果用户把它和技能一起放）
        context.getExternalFilesDir(null)?.let { out += File(File(File(it, "sandbox"), "skills"), NAME) }
        return out.distinctBy { it.absolutePath }
    }

    private fun stamp(f: File): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(f.lastModified()))

    fun load(context: android.content.Context): Snapshot {
        val cands = candidates(context).map {
            Candidate(
                path = it.absolutePath,
                exists = it.isFile,
                bytes = if (it.isFile) it.length() else 0L,
                mtime = if (it.isFile) stamp(it) else "",
            )
        }
        val first = candidates(context).firstOrNull { it.isFile }
            ?: return Snapshot("", emptyList(), "", cands, "")

        return runCatching {
            val root = JSONObject(first.readText())
            val arr = root.optJSONArray("skills") ?: JSONArray()
            val entries = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val rolesArr = o.optJSONArray("roles") ?: JSONArray()
                val roles = (0 until rolesArr.length()).mapNotNull { j ->
                    val r = rolesArr.optJSONObject(j) ?: return@mapNotNull null
                    RoleRow(
                        role = r.optString("role", "?"),
                        configured = r.optString("configured", ""),
                        resolved = r.optString("resolved", ""),
                        status = r.optString("status", ""),
                    )
                }
                Entry(
                    name = o.optString("name", ""),
                    display = o.optString("display", o.optString("name", "")),
                    roles = roles,
                )
            }
            Snapshot(root.optString("updated", ""), entries, first.absolutePath, cands, "")
        }.getOrElse { e ->
            Snapshot("", emptyList(), first.absolutePath, cands, e::class.simpleName + ": " + (e.message ?: ""))
        }
    }
}

/** 电脑侧 roles[].role 的中文说法;不认识的 role 原样显示。 */
@Composable
private fun roleLabel(role: String): String? = when (role) {
    "main" -> stringResource(R.string.sweep_ui_skill_role_main)
    "light" -> stringResource(R.string.sweep_ui_skill_role_light)
    "vision" -> stringResource(R.string.sweep_ui_skill_role_vision)
    else -> null
}

@Composable
internal fun SkillModelsSection(modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    val context = LocalContext.current

    // tick 变一次就重读一次：进入页面、回到前台、手动点「重新读取」都会 +1
    var tick by remember { mutableIntStateOf(0) }
    var snap by remember { mutableStateOf<SkillModelsFile.Snapshot?>(null) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(tick) {
        snap = withContext(Dispatchers.IO) { SkillModelsFile.load(context) }
    }

    GroupLabel(stringResource(R.string.sweep_ui_skill_models_title), modifier.padding(top = 12.dp))

    val s = snap
    if (s == null) {
        // 第一次读还没回来（842 字节，通常一帧内就绪）
        GroupCard(Modifier.testTag("skill-models-loading")) {
            Text(
                stringResource(R.string.sweep_ui_skill_models_loading), Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.ink,
            )
        }
        return
    }

    if (s.entries.isEmpty()) {
        GroupCard(Modifier.testTag("skill-models-empty")) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(
                            if (s.error.isNotBlank()) R.string.sweep_ui_skill_models_unreadable
                            else R.string.sweep_ui_skill_models_empty,
                        ),
                        Modifier.weight(1f),
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.ink,
                    )
                    TextButton({ tick++ }, Modifier.testTag("skill-models-reload")) { Text(stringResource(R.string.sweep_ui_skill_models_reload)) }
                }
                if (s.error.isNotBlank()) {
                    Text(s.error, Modifier.padding(top = 2.dp), fontSize = 12.sp, color = c.ink3)
                }
                // 把找过的路径和状态列出来 —— 空状态也能直接定位问题
                s.candidates.forEach { cand ->
                    Text(
                        (if (cand.exists) "✓ " else "✗ ") + cand.path +
                            if (cand.exists) stringResource(R.string.sweep_ui_skill_models_exists, cand.bytes, cand.mtime)
                            else stringResource(R.string.sweep_ui_skill_models_missing),
                        Modifier.padding(top = 6.dp),
                        fontSize = 10.5.sp, lineHeight = 15.sp, color = c.ink3,
                    )
                }
                Text(
                    stringResource(R.string.sweep_ui_skill_models_howto),
                    Modifier.padding(top = 8.dp), fontSize = 11.5.sp, lineHeight = 17.sp, color = c.ink3,
                )
            }
        }
        return
    }

    s.entries.forEach { entry ->
        GroupCard(Modifier.testTag("skill-models-" + entry.name)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        entry.display, Modifier.weight(1f), fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold,
                        color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    TextButton({ tick++ }, Modifier.testTag("skill-models-reload")) { Text(stringResource(R.string.sweep_ui_skill_models_refresh)) }
                }
                Text(
                    entry.name + if (s.updated.isNotBlank()) stringResource(R.string.sweep_ui_skill_models_export, s.updated) else "",
                    Modifier.padding(top = 2.dp),
                    fontSize = 11.5.sp, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                entry.roles.forEach { r ->
                    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                        Text(
                            (roleLabel(r.role) ?: r.role) +
                                if (r.configured.isNotBlank()) stringResource(R.string.sweep_ui_skill_models_configured, r.configured) else "",
                            fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (r.resolved.isBlank() || r.resolved == "-") stringResource(R.string.sweep_ui_skill_models_unused) else r.resolved,
                            Modifier.padding(top = 1.dp),
                            fontSize = 14.sp, lineHeight = 20.sp,
                            fontFamily = if (r.resolved != "-") FontFamily.Monospace else null,
                            fontWeight = FontWeight.Medium,
                            color = if (r.status == "ok") c.ink else c.ink3,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    stringResource(R.string.sweep_ui_skill_models_source, s.used),
                    Modifier.padding(top = 10.dp),
                    fontSize = 10.5.sp, color = c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    Text(
        stringResource(R.string.sweep_ui_skill_models_readonly_note),
        Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
        fontSize = 11.5.sp, lineHeight = 17.sp, color = c.ink3,
    )
}
