package nep.timeline.cirno.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import nep.timeline.cirno.R

/**
 * 设置页最底部的赞助支持卡片.
 *
 * <p>图片来自用户提供的赞助海报原图，只做等比例缩小以降低设置页解码后的内存占用；
 * 不重绘、不裁剪二维码，保留完整海报内容。二维码是视觉信息，给读屏用户提供明确说明.
 */
@Composable
fun SponsorCard() {
    SettingsCard("赞助支持") {
        Text(
            text = "如果这个项目对你有帮助，欢迎扫码赞助支持作者。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(8.dp))
        Image(
            painter = painterResource(R.drawable.sponsor_qr),
            contentDescription = "作者赞助二维码海报，可使用手机扫码支持",
            contentScale = ContentScale.FillWidth,
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium),
        )
    }
}
