package nep.timeline.cirno.ui

import android.app.Activity
import android.os.Build
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import nep.timeline.cirno.client.AppPrefs

/** 主题模式: 跟随系统 / 强制浅色 / 强制深色. */
enum class ThemeMode(val value: Int) {
    SYSTEM(0),
    LIGHT(1),
    DARK(2);

    companion object {
        fun fromValue(value: Int): ThemeMode = entries.firstOrNull { it.value == value } ?: SYSTEM
    }
}

/**
 * 备用主题（Blue）：不支持动态取色、且用户没有自定义主题色时使用.
 *
 * <p>只按 Material 3 的角色名定义颜色，UI 里一律通过 `MaterialTheme.colorScheme.xxx` 引用，
 * 不允许在组件里写死色值. 下面这些值是设计稿给定的蓝色系.
 */
private val BlueLightScheme = lightColorScheme(
    primary = Color(0xFF0B57D0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF041E49),
    secondary = Color(0xFF5A5C7C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE2F9),
    onSecondaryContainer = Color(0xFF131C2B),
    tertiary = Color(0xFF8B4A6B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFD8EE),
    onTertiaryContainer = Color(0xFF2E1125),
    background = Color(0xFFFAF9FD),
    onBackground = Color(0xFF1B1B1F),
    surface = Color(0xFFFAF9FD),
    onSurface = Color(0xFF1B1B1F),
    surfaceVariant = Color(0xFFE3E2E6),
    onSurfaceVariant = Color(0xFF44474E),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F3FA),
    surfaceContainer = Color(0xFFEEEDF3),
    surfaceContainerHigh = Color(0xFFE9E8EF),
    surfaceContainerHighest = Color(0xFFE3E2E6),
    surfaceDim = Color(0xFFDBD9E0),
    surfaceBright = Color(0xFFFAF9FD),
    inverseSurface = Color(0xFF303034),
    inverseOnSurface = Color(0xFFF2F0F4),
    inversePrimary = Color(0xFFA8C7FA),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C6D0),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val BlueDarkScheme = darkColorScheme(
    primary = Color(0xFFC0C2FD),
    onPrimary = Color(0xFF042C71),
    primaryContainer = Color(0xFF04409F),
    onPrimaryContainer = Color(0xFFE0E0FC),
    secondary = Color(0xFFC3C3E9),
    onSecondary = Color(0xFF2C2E4A),
    secondaryContainer = Color(0xFF424463),
    onSecondaryContainer = Color(0xFFE0E0FE),
    tertiary = Color(0xFFECB8D2),
    onTertiary = Color(0xFF4A1D33),
    tertiaryContainer = Color(0xFF6E334E),
    onTertiaryContainer = Color(0xFFFFD8E7),
    background = Color(0xFF131317),
    onBackground = Color(0xFFE2E2E8),
    surface = Color(0xFF131317),
    onSurface = Color(0xFFE2E2E8),
    surfaceVariant = Color(0xFF343439),
    onSurfaceVariant = Color(0xFFC6C5D2),
    surfaceContainerLowest = Color(0xFF0E0E12),
    surfaceContainerLow = Color(0xFF1B1B1F),
    surfaceContainer = Color(0xFF1F1F23),
    surfaceContainerHigh = Color(0xFF2A2A2E),
    surfaceContainerHighest = Color(0xFF343439),
    surfaceDim = Color(0xFF131317),
    surfaceBright = Color(0xFF39393E),
    inverseSurface = Color(0xFFE2E2E8),
    inverseOnSurface = Color(0xFF303034),
    inversePrimary = Color(0xFF3757BA),
    outline = Color(0xFF90909C),
    outlineVariant = Color(0xFF464651),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
)

/**
 * Material 3 Expressive 形状.
 *
 * <p>圆角整体放大: 卡片 32dp (`large`)、对话框 / 底部面板 40dp (`extraLarge`)、
 * 输入框 / 按钮这种胶囊形在调用处用 `CircleShape` 或 `extraLarge`.
 */
private val CirnoShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(24.dp),
    large = RoundedCornerShape(32.dp),
    extraLarge = RoundedCornerShape(40.dp),
)

/**
 * Expressive 动效曲线.
 *
 * <p>material3 1.4.0 的 `MotionScheme.expressive()` 还是 internal（编译不过），所以这里手写
 * 等价的两条弹簧曲线：位置类动画带一点回弹，透明度 / 颜色类动画不带回弹，避免闪.
 * 用法：`tween` 换成 `CirnoMotion.spatial()` / `CirnoMotion.fade()`.
 */
object CirnoMotion {
    /** 位置 / 尺寸变化: 轻微回弹. */
    fun <T> spatial(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.78f,
        stiffness = Spring.StiffnessMediumLow,
    )

    /** 淡入淡出 / 颜色变化: 不回弹. */
    fun <T> fade(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )
}

/**
 * 全局主题入口: 所有 Activity 的 setContent 都包一层它.
 *
 * <ul>
 *     <li>主题模式跟随系统 / 强制浅色 / 强制深色;</li>
 *     <li>莫奈取色: Android 12+ 的 dynamicLight/DarkColorScheme, 从壁纸取色;</li>
 *     <li>不支持动态取色时用 Blue 备用配色;</li>
 *     <li>用户自定义主题色仍然优先于备用配色 (老功能保留);</li>
 *     <li>Expressive 动效: 屏幕过渡 / 状态变化带轻微回弹的弹簧曲线.</li>
 * </ul>
 *
 * <p>状态栏 / 导航栏图标颜色会跟着深浅色切换, 否则深色主题下会出现深色图标配深色背景.
 */
@Composable
fun CirnoTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val mode = AppPrefs.themeMode
    val monet = AppPrefs.monetEnabled
    val seed = AppPrefs.themeSeed

    val dark = when (mode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val colorScheme = when {
        // 1. 动态取色 (Android 12+): 跟随壁纸.
        monet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        // 2. 用户自定义主题色 (老功能): 只在改过种子色时生效.
        seed != AppPrefs.DEFAULT_SEED -> seedColorScheme(Color(seed), dark)
        // 3. 备用蓝色主题.
        dark -> BlueDarkScheme
        else -> BlueLightScheme
    }

    // 自定义背景开启时把大面积表面做成半透明，让背景图 / 渐变透出来；
    // 卡片、底栏、弹窗仍然保留足够的底色，保证文字可读.
    val themedScheme = if (!hasCustomBackground()) {
        colorScheme
    } else {
        val veil = (1f - 0.42f * AppPrefs.backgroundAlpha).coerceIn(0.50f, 0.96f)
        fun Color.withVeil(extra: Float = 0f): Color =
            copy(alpha = (veil + extra).coerceIn(0.35f, 0.97f))
        colorScheme.copy(
            background = colorScheme.background.withVeil(),
            surface = colorScheme.surface.withVeil(),
            surfaceVariant = colorScheme.surfaceVariant.withVeil(0.05f),
            surfaceDim = colorScheme.surfaceDim.withVeil(0.06f),
            surfaceBright = colorScheme.surfaceBright.withVeil(0.06f),
            surfaceContainerLowest = colorScheme.surfaceContainerLowest.withVeil(0.02f),
            surfaceContainerLow = colorScheme.surfaceContainerLow.withVeil(0.05f),
            surfaceContainer = colorScheme.surfaceContainer.withVeil(0.08f),
            surfaceContainerHigh = colorScheme.surfaceContainerHigh.withVeil(0.10f),
            surfaceContainerHighest = colorScheme.surfaceContainerHighest.withVeil(0.12f),
        )
    }

    val view = LocalView.current
    SideEffect {
        val activity = view.context as? Activity ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(activity.window, view)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }

    MaterialTheme(
        colorScheme = themedScheme,
        shapes = CirnoShapes,
        typography = Typography(),
        content = content
    )
}

/**
 * 用种子色生成一套 Material3 配色 (自定义主题色).
 *
 * <p>不引入额外的取色库: 把种子色转成 HSL, 再按 Material3 的明度规则生成
 * primary / secondary / tertiary / surface 系列. 色相始终保持种子色的色相,
 * 所以换什么颜色, 整体风格都会跟着变.
 */
fun seedColorScheme(seed: Color, dark: Boolean): ColorScheme {
    val hsl = FloatArray(3)
    androidx.core.graphics.ColorUtils.colorToHSL(seed.toArgb(), hsl)
    val hue = hsl[0]
    val sat = hsl[1].coerceAtLeast(0.30f)

    val base = if (dark) BlueDarkScheme else BlueLightScheme

    fun tone(hueOffset: Float, saturation: Float, lightness: Float): Color {
        val h = ((hue + hueOffset) % 360f + 360f) % 360f
        return Color.hsl(h, saturation.coerceIn(0f, 1f), lightness.coerceIn(0f, 1f))
    }

    val primary = tone(0f, maxOf(sat, 0.42f), if (dark) 0.78f else 0.42f)
    val onPrimary = tone(0f, sat, if (dark) 0.12f else 0.99f)
    val primaryContainer = tone(0f, sat * 0.85f, if (dark) 0.28f else 0.90f)
    val onPrimaryContainer = tone(0f, sat * 0.90f, if (dark) 0.92f else 0.12f)

    val secondary = tone(22f, maxOf(sat * 0.72f, 0.30f), if (dark) 0.74f else 0.40f)
    val onSecondary = tone(22f, sat * 0.80f, if (dark) 0.12f else 0.99f)
    val secondaryContainer = tone(22f, sat * 0.60f, if (dark) 0.26f else 0.90f)
    val onSecondaryContainer = tone(22f, sat * 0.85f, if (dark) 0.92f else 0.12f)

    val tertiary = tone(55f, maxOf(sat * 0.85f, 0.35f), if (dark) 0.76f else 0.40f)
    val onTertiary = tone(55f, sat * 0.80f, if (dark) 0.12f else 0.99f)
    val tertiaryContainer = tone(55f, sat * 0.60f, if (dark) 0.26f else 0.90f)
    val onTertiaryContainer = tone(55f, sat * 0.85f, if (dark) 0.92f else 0.12f)

    val surface = tone(0f, if (dark) sat * 0.12f else sat * 0.06f, if (dark) 0.07f else 0.985f)
    val onSurface = tone(0f, if (dark) sat * 0.15f else sat * 0.25f, if (dark) 0.90f else 0.11f)
    val surfaceVariant = tone(0f, if (dark) sat * 0.18f else sat * 0.12f, if (dark) 0.18f else 0.93f)
    val onSurfaceVariant = tone(0f, if (dark) sat * 0.25f else sat * 0.30f, if (dark) 0.72f else 0.35f)
    val outline = tone(0f, sat * 0.30f, if (dark) 0.52f else 0.56f)
    val outlineVariant = tone(0f, sat * 0.20f, if (dark) 0.30f else 0.82f)

    val surfaceContainerLowest = tone(0f, sat * 0.06f, if (dark) 0.04f else 1.00f)
    val surfaceContainerLow = tone(0f, sat * 0.08f, if (dark) 0.10f else 0.97f)
    val surfaceContainer = tone(0f, sat * 0.09f, if (dark) 0.13f else 0.95f)
    val surfaceContainerHigh = tone(0f, sat * 0.10f, if (dark) 0.16f else 0.93f)
    val surfaceContainerHighest = tone(0f, sat * 0.12f, if (dark) 0.20f else 0.91f)
    val surfaceDim = tone(0f, sat * 0.10f, if (dark) 0.06f else 0.87f)
    val surfaceBright = tone(0f, sat * 0.06f, if (dark) 0.24f else 0.985f)
    val inverseSurface = tone(0f, sat * 0.10f, if (dark) 0.90f else 0.20f)
    val inverseOnSurface = tone(0f, sat * 0.12f, if (dark) 0.20f else 0.95f)
    val inversePrimary = tone(0f, sat * 0.60f, if (dark) 0.42f else 0.78f)

    return base.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        inversePrimary = inversePrimary,
        secondary = secondary,
        onSecondary = onSecondary,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary,
        onTertiary = onTertiary,
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = onTertiaryContainer,
        background = surface,
        onBackground = onSurface,
        surface = surface,
        onSurface = onSurface,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = onSurfaceVariant,
        surfaceTint = primary,
        inverseSurface = inverseSurface,
        inverseOnSurface = inverseOnSurface,
        outline = outline,
        outlineVariant = outlineVariant,
        surfaceDim = surfaceDim,
        surfaceBright = surfaceBright,
        surfaceContainerLowest = surfaceContainerLowest,
        surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
    )
}
