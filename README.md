# vivo 输入法增强（vivoime）

面向 vivo 输入法 Pro（`com.vivo.ai.ime.nex`）的 LSPosed / libxposed 模块：液态玻璃按键、面板材质接管、材质帧率修复，附带 COUI-Kit 风格设置页。

> 仅用于自己设备上的外观定制。请自行确认所在地区与设备保修条款。

## 下载

[**v1.0.0-ime3.9.5**](https://github.com/NanalyCollins/vivoime/releases/tag/v1.0.0-ime3.9.5) · 到 [Releases](https://github.com/NanalyCollins/vivoime/releases) 取最新 APK

**适用输入法版本**：vivo 输入法 Pro `3.9.5.2612171`（实测通过）；保留 3.9.4 旧版混淆类名回退。

## 功能

- **液态玻璃按键**：接管 `cl.o#k`（3.9.5 为 `hl.o#k` / `hl.c#k`）按键底图绘制，在按键上自绘玻璃填充、边缘高光与折射内缘（不依赖皮肤）。
- **面板材质接管**：hook `KeyboardGlassManager#applyMaterialPreset`，用自定义 `GlassMaterialPreset`（模糊半径 / 不透明度 / 折射强度）替换 vivo 原版预设。
- **材质补齐**：部分 App（如微信）vivo 不会给键盘挂材质，模块通过父链定位 `panelView` 兜底挂载。
- **切键盘不丢折射**：中英 / 数字 / 九键布局切换后，按「按键列表身份 + 键位矩形」签名检测变化，多点重挂材质并强制重绘键盘（含 26↔26 同键数切换）。
- **材质帧率**：hook `GlassFpsController#scheduleFpsDowngrade`，取消 vivo 的 45fps→10fps 降级，保持 60–120fps。
- **替代面板隐藏**：表情 / 符号 / 键盘选择页盖住键盘时隐藏按键玻璃，避免透出。
- **设置页**：Jetpack Compose + [COUI-Kit](https://github.com/ItosEO/COUI-Kit) 17.0.0，折叠大标题、分组卡片、开关与滑杆，通过 LSPosed 远程偏好实时生效。

## 安装

1. 安装 APK；
2. LSPosed 里启用模块，作用域勾选「vivo 输入法」（`com.vivo.ai.ime.nex`）；
3. 重启输入法进程或重启手机。

## 环境

| 项 | 版本 |
|---|---|
| AGP | 9.5.3（内置 Kotlin，勿再加 `org.jetbrains.kotlin.android`） |
| Gradle | 9.7.1 |
| Kotlin Compose 插件 | 2.4.21 |
| compileSdk | 37 / minor 2，buildTools 37.0.0 |
| minSdk / targetSdk | 31 / 36 |
| COUI-Kit | `io.github.itoseo:coui` + `coui-material3` + `coui-icons` 17.0.0 |
| libxposed | `api` 102.0.0（compileOnly）/ `service` 102.0.0 |

## 构建

```bash
# 1) 配置 SDK 路径
cp local.properties.example local.properties
# 编辑 sdk.dir=/path/to/android-sdk

# 2) 配置签名（gradle 属性或环境变量，仓库不含 keystore）
export RELEASE_STORE_FILE=/path/to/keystore.jks
export RELEASE_STORE_PASSWORD=******
export RELEASE_KEY_ALIAS=your_alias
export RELEASE_KEY_PASSWORD=******

# 3) 构建
gradle :app:assembleRelease
```

未提供签名密码时产物为未签名 APK（`app/build/outputs/apk/release/`）。

## 目录

```
app/src/main/java/io/github/mangi/vivoime/
├── ModuleEntry.java     # libxposed 入口：全部 hook
├── GlassRenderer.java   # 按键玻璃自绘、面板材质接管、预设覆盖
├── SettingsActivity.kt  # COUI 设置页（Compose）
└── App.kt               # Coui.initialize(CouiMaterial3Style())
app/src/main/resources/META-INF/xposed/   # module.prop / scope.list / java_init.list
```

## 关键 hook 一览

| 目标 | 作用 |
|---|---|
| `cl.o#k(Drawable, Canvas)` | 接管按键底图，自绘玻璃 |
| `KeyboardGlassManager#applyMaterialPreset` | 替换 vivo 玻璃预设 |
| `SkinModuleImpl#applyGlassMaterialToPanel` | 面板材质补齐 |
| `GlassFpsController#scheduleFpsDowngrade` | 取消帧率降级 |
| `k9.d#s` | 强制液态玻璃白名单 |
| `kd.a#m,s` / `h2.a#d` / `isBlurTheme` | 全场景强制挂载材质 |

## 已知限制

- 键盘画布是**软件渲染**，`RuntimeShader`（AGSL）不可用，因此逐键真折射无法实现；当前折射由 vivo 面板材质 + 每键自绘高光/暗边组合而成。
- 每键挂官方材质（overlay View）会在表情/符号页透出，已废弃。
- vivo 输入法版本更新后混淆名可能变化，需要重新核对字段与方法名。

## 许可

MIT
