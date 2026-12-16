package io.github.mangi.vivoime

import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.input.CouiHapticFeedback
import com.itos.coui.input.performCouiHapticFeedback
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Divider
import com.itos.coui.layout.Group
import com.itos.coui.layout.Item
import com.itos.coui.layout.Scaffold
import com.itos.coui.layout.rememberCouiImeInsets
import com.itos.coui.scroll.couiVerticalScroll
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.slider.Slider
import com.itos.coui.switch.Switch
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text as CouiText
import com.itos.coui.theme.CouiTheme
import com.itos.coui.theme.CouiPresets
import com.itos.coui.theme.LocalCouiDarkTheme
import com.itos.coui.topappbar.CouiTopAppBarDefaults
import com.itos.coui.topappbar.LargeTopAppBar
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

private const val GROUP = "vivoime"

/** 远程偏好（LSPosed）桥接；作用域进程实时生效。 */
object RemotePrefs {
    var prefs: SharedPreferences? by mutableStateOf(null)
    var status: String by mutableStateOf("正在连接 LSPosed 服务…")

    fun bind() {
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(service: XposedService) {
                prefs = runCatching { service.getRemotePreferences(GROUP) }.getOrNull()
                status = "已连接 ${service.frameworkName} · API ${service.apiVersion}"
            }

            override fun onServiceDied(service: XposedService) {
                prefs = null
                status = "LSPosed 服务已断开，请重新打开本页"
            }
        })
    }
}

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (RemotePrefs.prefs == null) RemotePrefs.bind()
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
                primary = (if (dark) CouiPresets.Dark else CouiPresets.Light).accent,
            )
            MaterialTheme(colorScheme = scheme) {
                CompositionLocalProvider(LocalCouiDarkTheme provides dark) {
                    SettingsScreen(dark)
                }
            }
        }
    }
}

private class Keys(private val p: SharedPreferences) {
    fun bool(k: String, def: Boolean) = p.getBoolean(k, def)
    fun int(k: String, def: Int) = p.getInt(k, def)
    fun setBool(k: String, v: Boolean) = p.edit().putBoolean(k, v).apply()
    fun setInt(k: String, v: Int) = p.edit().putInt(k, v).apply()
}

@Composable
private fun SettingsScreen(dark: Boolean) {
    val prefs = RemotePrefs.prefs
    var tick by remember { mutableStateOf(0) }
    val colors = CouiPageDefaults.themeColors(dark)
    val scroll = rememberScrollState()
    val behavior = CouiTopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        canScroll = { scroll.maxValue > 0 })
    val density = LocalDensity.current
    val imeInsets = rememberCouiImeInsets()
    // 大标题与系统设置的大标题对齐：用 dp 固定（40dp/22dp），不随 fontScale(0.9) 被缩小。
    val expandedTitle = remember(density) {
        TextStyle(fontSize = with(density) { 40.dp.toSp() }, fontWeight = FontWeight.SemiBold)
    }
    val collapsedTitle = remember(density) {
        TextStyle(fontSize = with(density) { 22.dp.toSp() }, fontWeight = FontWeight.SemiBold)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().background(colors.background)
            .windowInsetsPadding(imeInsets)
            .nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(text = "vivo输入法增强", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                scrollBehavior = behavior,
                dark = dark,
                expandedTitleStyle = expandedTitle,
                collapsedTitleStyle = collapsedTitle,
                colors = CouiTopAppBarDefaults.colors(titleColor = colors.title, dark = dark),
            )
        },
        containerColor = colors.background,
    ) { innerPadding ->
        val contentPadding = remember(behavior, innerPadding, density) {
            behavior.state.contentPadding(innerPadding, density)
        }
        Column(
            Modifier.fillMaxSize().couiVerticalScroll(scroll)
                .padding(contentPadding).consumeWindowInsets(innerPadding)
                .padding(bottom = CouiPageDefaults.groupSpacing),
        ) {
            if (prefs == null) {
                Group(footer = RemotePrefs.status) {
                    Item(title = { CouiText(text = "未连接到 LSPosed", kind = CouiTextKind.ItemTitle, color = colors.title) })
                }
                return@Column
            }
            val k = remember(prefs, tick) { Keys(prefs) }

            Group(title = "液态玻璃") {
                SwitchRow(dark, "启用液态玻璃键盘", k.bool("glass_enabled", true),
                    "关闭后回到系统原生键盘外观") { k.setBool("glass_enabled", it); tick++ }
                Divider()
                SliderRow(dark, "玻璃不透明度", k.int("glass_alpha", 22), 0f..100f,
                    "${k.int("glass_alpha", 22)}%", "按键玻璃层的填充浓度") { k.setInt("glass_alpha", it); tick++ }
                Divider()
                SliderRow(dark, "模糊半径", k.int("blur_radius", 32), 0f..120f,
                    "${k.int("blur_radius", 32)}", "背景采样模糊强度，0 为不模糊") { k.setInt("blur_radius", it); tick++ }
                Divider()
                SliderRow(dark, "折射强度", k.int("refract_intensity", 140), 0f..300f,
                    "${k.int("refract_intensity", 140)}", "液态玻璃边缘折射，越大越明显") { k.setInt("refract_intensity", it); tick++ }
                Divider()
                SliderRow(dark, "按键圆角", k.int("glass_radius_dp", 14), 0f..28f,
                    "${k.int("glass_radius_dp", 14)}dp") { k.setInt("glass_radius_dp", it); tick++ }
                Divider()
                SliderRow(dark, "边缘高光", k.int("glass_highlight", 30), 0f..100f,
                    "${k.int("glass_highlight", 30)}") { k.setInt("glass_highlight", it); tick++ }
                Divider()
                SliderRow(dark, "阴影强度", k.int("glass_shadow", 50), 0f..100f,
                    "${k.int("glass_shadow", 50)}") { k.setInt("glass_shadow", it); tick++ }
                Divider()
                SliderRow(dark, "材质刷新率", k.int("glass_fps", 120), 60f..120f,
                    "${k.int("glass_fps", 120)} fps", "系统默认会降到 10fps，这里保持高帧率") {
                    k.setInt("glass_fps", it); tick++
                }
            }

            Group(title = "兼容", footer = "部分 App（如微信）系统不会给键盘挂材质，开启后由模块补齐。") {
                SwitchRow(dark, "全场景强制挂载材质", k.bool("force_all_material", true)) {
                    k.setBool("force_all_material", it); tick++
                }
                Divider()
                SwitchRow(dark, "强制液态玻璃白名单", k.bool("force_liquid_glass", true),
                    "让未列入系统白名单的 App 也用玻璃键盘") { k.setBool("force_liquid_glass", it); tick++ }
            }

            Group(title = "调试") {
                SwitchRow(dark, "调试日志", k.bool("debug_log", false),
                    "排查问题时开启，会输出诊断日志") { k.setBool("debug_log", it); tick++ }
            }

            Group(footer = "vivo输入法增强 · ${BuildConfig.VERSION_NAME}") {
                Item(title = { CouiText(text = "LSPosed 连接", kind = CouiTextKind.ItemTitle, color = colors.title) },
                    summary = { CouiText(text = RemotePrefs.status, kind = CouiTextKind.ItemSummary, color = colors.summary) })
            }
        }
    }
}

@Composable
private fun SwitchRow(
    dark: Boolean,
    title: String,
    checked: Boolean,
    summary: String? = null,
    onChange: (Boolean) -> Unit,
) {
    val colors = CouiPageDefaults.themeColors(dark)
    val view = LocalView.current
    val source = remember { MutableInteractionSource() }
    Item(
        modifier = Modifier.couiButtonFeedback(dark, source, true, list = true)
            .toggleable(checked, source, null, true, Role.Switch) { target ->
                view.performCouiHapticFeedback(CouiHapticFeedback.Switch)
                onChange(target)
            },
        title = { CouiText(text = title, kind = CouiTextKind.ItemTitle, color = colors.title) },
        summary = summary?.let { { CouiText(text = it, kind = CouiTextKind.ItemSummary, color = colors.summary) } },
        trailing = {
            Switch(Modifier.padding(start = 16.dp), checked, null, dark,
                interactionSource = source, onDragCheckedChange = onChange)
        },
    )
}

@Composable
private fun SliderRow(
    dark: Boolean,
    title: String,
    value: Int,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    summary: String? = null,
    onCommit: (Int) -> Unit,
) {
    val colors = CouiPageDefaults.themeColors(dark)
    var local by remember(value) { mutableStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth()) {
        Item(
            title = { CouiText(text = title, kind = CouiTextKind.ItemTitle, color = colors.title) },
            summary = summary?.let { { CouiText(text = it, kind = CouiTextKind.ItemSummary, color = colors.summary) } },
            trailing = {
                CouiText(
                    text = valueText, kind = CouiTextKind.ItemValue, color = colors.summary,
                    modifier = Modifier.widthIn(max = 96.dp).padding(start = 16.dp),
                    textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            },
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = CouiPageDefaults.rowPadding)
                .padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Slider(
                Modifier.fillMaxWidth().semantics { contentDescription = title },
                local, { local = it }, dark = dark, shape = CouiCapsuleShape,
                valueRange = range, steps = 0, showTickMarks = false,
                onValueChangeFinished = { onCommit(local.toInt()) },
            )
        }
    }
}
