package com.wangzan101.mika.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaCard
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

/**
 * 许可证页上第三方组件的数据;与仓库 licenses/THIRD_PARTY_NOTICES.md 的条目一一对应(LicensesTest 核对)。
 * 文字都在 res 下各语言目录的 strings_licenses.xml 里;组件名、许可证名、包名、URL 与文件名照原样保留,不翻译。
 */
object Licenses {
    data class Entry(val name: String, val license: String, val note: String)

    /** PRoot(GPL)与 talloc(LGPL)的源码怎么提供:合规说明,随界面语言变。 */
    val GPL_SOURCE_OFFER: String get() = tr(R.string.licenses_gpl_source_offer)

    /** 自带 Alpine 运行环境里软件包清单的说明。 */
    val RUNTIME_NOTE: String get() = tr(R.string.licenses_runtime_note)

    /** 自带运行环境里的软件包(assets/runtime/packages.json,由 tools/sandbox/build-runtime.py 生成)。 */
    fun runtimePackages(json: String): List<Entry> =
        Json.parseToJsonElement(json).jsonObject.getValue("packages").jsonArray.map { e ->
            val o = e.jsonObject
            fun f(k: String) = o[k]?.jsonPrimitive?.content.orEmpty()
            Entry(f("name"), f("license"), tr(R.string.licenses_package_note, f("version"), f("url")))
        }

    val ENTRIES: List<Entry> get() = listOf(
        Entry(tr(R.string.licenses_name_acs), "Apache-2.0", tr(R.string.licenses_note_acs)),
        Entry(tr(R.string.licenses_name_proot), "GPL-2.0-or-later", tr(R.string.licenses_note_proot, GPL_SOURCE_OFFER)),
        Entry(tr(R.string.licenses_name_talloc), "LGPL-3.0-or-later", tr(R.string.licenses_note_talloc)),
        Entry(tr(R.string.licenses_name_commons_compress), "Apache-2.0", tr(R.string.licenses_note_commons_compress)),
        Entry(tr(R.string.licenses_name_commons_codec), "Apache-2.0", tr(R.string.licenses_note_commons_codec)),
        Entry(tr(R.string.licenses_name_commons_io), "Apache-2.0", tr(R.string.licenses_note_commons_io)),
        Entry(tr(R.string.licenses_name_commons_lang), "Apache-2.0", tr(R.string.licenses_note_commons_lang)),
        Entry(tr(R.string.licenses_name_kotlin_stdlib), "Apache-2.0", tr(R.string.licenses_note_kotlin_stdlib)),
        Entry(tr(R.string.licenses_name_kotlinx_coroutines), "Apache-2.0", tr(R.string.licenses_note_kotlinx_coroutines)),
        Entry(tr(R.string.licenses_name_kotlinx_serialization), "Apache-2.0", tr(R.string.licenses_note_kotlinx_serialization)),
        Entry(tr(R.string.licenses_name_opentelemetry), "Apache-2.0", tr(R.string.licenses_note_opentelemetry)),
        Entry(tr(R.string.licenses_name_protobuf), "BSD-3-Clause", tr(R.string.licenses_note_protobuf)),
        Entry(tr(R.string.licenses_name_okhttp), "Apache-2.0", tr(R.string.licenses_note_okhttp)),
        Entry(tr(R.string.licenses_name_okio), "Apache-2.0", tr(R.string.licenses_note_okio)),
        Entry(tr(R.string.licenses_name_androidx), "Apache-2.0", tr(R.string.licenses_note_androidx)),
        Entry(tr(R.string.licenses_name_listenablefuture), "Apache-2.0", tr(R.string.licenses_note_listenablefuture)),
        Entry(tr(R.string.licenses_name_scrcpy), "Apache-2.0", tr(R.string.licenses_note_scrcpy)),
        Entry(tr(R.string.licenses_name_calls), "Apache-2.0", tr(R.string.licenses_note_calls)),
        Entry(tr(R.string.licenses_name_alpine), tr(R.string.licenses_license_per_package), RUNTIME_NOTE),
        Entry(tr(R.string.licenses_name_xz_java), "0BSD", tr(R.string.licenses_note_xz_java)),
        Entry(tr(R.string.licenses_name_zxing), "Apache-2.0", tr(R.string.licenses_note_zxing)),
        Entry(tr(R.string.licenses_name_commonmark), "BSD-2-Clause", tr(R.string.licenses_note_commonmark)),
        Entry(tr(R.string.licenses_name_xterm), "MIT", tr(R.string.licenses_note_xterm)),
    )
}

/**
 * 许可证页(关于页底部「Apache-2.0 开源许可」进来):先是许可证原文(assets/licenses/Apache-2.0.txt),
 * 下面列出随 Mika 发布的第三方组件,一个组件一行(名称、许可证),说明在行下面;页脚指向完整文本。
 */
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val licenseText = remember {
        runCatching { context.assets.open(LICENSE_ASSET).use { it.readBytes().decodeToString() } }.getOrDefault("")
    }
    val runtime = remember {
        runCatching { context.assets.open("runtime/packages.json").use { Licenses.runtimePackages(it.readBytes().decodeToString()) } }
            .getOrDefault(emptyList())
    }
    val thirdParty = Licenses.ENTRIES.filter { it.name != tr(R.string.licenses_name_acs) } + runtime
    SubPage(AboutCopy.LICENSE_TITLE, onBack) {
        if (licenseText.isNotEmpty()) {
            MikaCard(Modifier.padding(bottom = 12.dp).testTag("license-text")) {
                Text(
                    licenseText.trimEnd(), Modifier.padding(16.dp),
                    style = MikaType.Hint.copy(fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, lineHeight = 19.sp),
                    color = MikaTheme.colors.ink2,
                )
            }
        }
        GroupLabel(stringResource(R.string.licenses_third_party, thirdParty.size))
        GroupCard {
            thirdParty.forEachIndexed { i, e ->
                Column {
                    ListRow(null, e.name, e.license, first = i == 0)
                    Text(e.note, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), style = MikaType.Hint, color = MikaTheme.colors.ink2)
                }
            }
        }
        FooterNote(stringResource(R.string.licenses_footer))
    }
}

private const val LICENSE_ASSET = "licenses/Apache-2.0.txt"
