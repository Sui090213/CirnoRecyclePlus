package nep.timeline.cirno.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * 关键操作完成后的简短读屏播报.
 *
 * <p>直接调用 View.announceForAccessibility, 不依赖 Toast 是否被系统读屏播报;
 * 返回的 lambda 可在协程 / 回调里安全调用 (调用方保证在主线程更新状态后触发).
 */
@Composable
@Suppress("DEPRECATION")
fun rememberAccessibilityAnnouncer(): (String) -> Unit {
    val view = LocalView.current
    return remember(view) {
        { message ->
            if (message.isNotBlank())
                view.announceForAccessibility(message)
        }
    }
}
