package com.wangzan101.mika.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.theme.MikaTheme
import org.json.JSONObject
import java.io.File

/**
 * 技能模型（只读）：把电脑上技能导出的 roles 表原样显示出来。
 *
 * 为什么要这块：ACS 自己的「AI 引擎」是**全局**的——按用途（主模型/看图/轻量…）选模型，
 * 技能没有自己的模型层级。而电脑上的技能（如 xin-liuhe-jineng）支持
 * 「按角色选模型 + 继承 + 可关掉」。这块只做展示，让手机上能看到那个技能到底用了什么模型，
 * **不改 ACS 的任何调用行为**。
 *
 * 数据来源：[file]（默认 files/skill-models.json），由电脑侧导出后 adb push 进来：
 *   llm.py export  →  adb push …/files/skill-models.json
 * 文件不存在时给一句可照做的提示，不报错。
 */
internal object SkillModelsFile {
    const val NAME = "skill-models.json"

    data class RoleRow(val role: String, val configured: String, val resolved: String, val status: String)

    data class Entry(val name: String, val display: String, val roles: List<RoleRow>)

    data class Snapshot(val updated: String, val entries: List<Entry>, val path: String, val exists: Boolean)

    fun file(context: android.content.Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, NAME)

    fun load(context: android.content.Context): Snapshot {
        val f = file(context)
        if (!f.exists()) return Snapshot("", emptyList(), f.absolutePath, false)
        return runCatching {
            val root = JSONObject(f.readText())
            val arr = root.optJSONArray("skills") ?: org.json.JSONArray()
            val entries = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val rolesArr = o.optJSONArray("roles") ?: org.json.JSONArray()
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
            Snapshot(root.optString("updated", ""), entries, f.absolutePath, true)
        }.getOrElse { Snapshot("", emptyList(), f.absolutePath, true) }
    }
}

private val ROLE_NAMES = mapOf(
    "main" to "主模型 · 写叙述",
    "light" to "轻量模型 · 短问答",
    "vision" to "看图模型 · 本技能不用",
)

@Composable
internal fun SkillModelsSection(modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    val context = LocalContext.current
    val snap = remember(context) { SkillModelsFile.load(context) }

    GroupLabel("技能模型", modifier.padding(top = 12.dp))

    if (!snap.exists || snap.entries.isEmpty()) {
        GroupCard(Modifier.testTag("skill-models-empty")) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text("还没有技能模型表", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                Text(
                    "在电脑上运行：llm.py export，然后把 " + SkillModelsFile.NAME +
                        " 推到这台手机的 " + snap.path.substringBeforeLast('/') + "/ 下。",
                    Modifier.padding(top = 4.dp),
                    fontSize = 12.5.sp, lineHeight = 18.sp, color = c.ink3,
                )
            }
        }
        return
    }

    snap.entries.forEach { entry ->
        GroupCard(Modifier.testTag("skill-models-" + entry.name)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text(
                    entry.display, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold,
                    color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    entry.name + if (snap.updated.isNotBlank()) " · 导出 " + snap.updated else "",
                    Modifier.padding(top = 2.dp),
                    fontSize = 11.5.sp, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                entry.roles.forEach { r ->
                    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                        Text(
                            (ROLE_NAMES[r.role] ?: r.role) +
                                if (r.configured.isNotBlank()) "　配置 " + r.configured else "",
                            fontSize = 12.sp, lineHeight = 16.sp, color = c.ink3,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (r.resolved.isBlank() || r.resolved == "-") "不用" else r.resolved,
                            Modifier.padding(top = 1.dp),
                            fontSize = 14.sp, lineHeight = 20.sp,
                            fontFamily = if (r.resolved != "-") FontFamily.Monospace else null,
                            fontWeight = FontWeight.Medium,
                            color = if (r.status == "ok") c.ink else c.ink3,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    Text(
        "只读：技能用哪个模型由电脑侧 model_config.json 决定；这里显示的就是那份配置解析后的结果。" +
            "ACS 自己的对话仍然走上面「用途」里选的模型。",
        Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
        fontSize = 11.5.sp, lineHeight = 17.sp, color = c.ink3,
    )
}
