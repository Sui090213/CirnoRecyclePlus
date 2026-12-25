package nep.timeline.cirno.screen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import nep.timeline.cirno.client.Announcement
import nep.timeline.cirno.client.AnnouncementChecker
import nep.timeline.cirno.client.AppPrefs

/** 回到前台后最多 5 分钟检查一次公告: 改完远端文件切后台再回来就能看到, 又不会频繁打网络. */
private const val ANNOUNCEMENT_CHECK_INTERVAL_MS = 5 * 60 * 1000L

/**
 * 远程公告宿主: 包住整个 App 内容, 在顶部叠加一条公告横条.
 *
 * <p>行为约定:
 * <ul>
 *     <li>启动 / 回到前台时在后台拉一次公告 (5 分钟内不重复请求), **5 秒超时**,
 *         不阻塞、不打断用户操作;</li>
 *     <li>拿到且是「新」公告 (id 或内容变了) → 顶部小横条, 点击在原界面上展开二级悬浮卡片,
 *         同时压暗背景;</li>
 *     <li>level 为 critical / urgent / emergency / alert / high 的**紧急公告** → 全屏通知
 *         (压暗整屏 + 居中大卡片, 点「我知道了」或返回键才消失, 确认前不写入「已读」);</li>
 *     <li>拉取失败 → 红色提醒横条, 3 秒后自动消失 (用户点了也可以手动关);</li>
 *     <li>已经看过同一条 (id + 内容都相同) 不再重复弹.</li>
 * </ul>
 */
@Composable
fun AnnouncementHost(content: @Composable () -> Unit) {
    var announcement by remember { mutableStateOf<Announcement?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var visible by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    // 紧急公告: 全屏通知, 点「我知道了」才消失; 关掉之前不写入「已读」, 下次启动还会再提醒.
    var urgent by remember { mutableStateOf(false) }

    suspend fun checkAnnouncement() {
        val result = withContext(Dispatchers.IO) { AnnouncementChecker.fetch() }
        when (result) {
            is AnnouncementChecker.Result.Available -> {
                val item = result.announcement
                // 去重键 = id + 内容指纹: 只改标题/正文/level 也算新公告, 内容没变就不会重复弹.
                val seenKey = AnnouncementChecker.seenKey(item)
                if (AppPrefs.lastAnnouncementId() != seenKey) {
                    announcement = item
                    errorMessage = null
                    if (AnnouncementChecker.isUrgent(item.level)) {
                        // 紧急公告: 不弹小横条, 直接全屏通知; 先不标记已读.
                        visible = false
                        urgent = true
                    } else {
                        visible = true
                        urgent = false
                        AppPrefs.markAnnouncementSeen(seenKey)
                    }
                }
            }

            is AnnouncementChecker.Result.Failed -> {
                announcement = null
                urgent = false
                expanded = false
                errorMessage = result.message
                visible = true
            }

            AnnouncementChecker.Result.Empty -> {
                announcement = null
                errorMessage = null
                visible = false
                urgent = false
                expanded = false
            }
        }
    }

    // 每次回到前台检查一次 (5 分钟内不重复请求): 改远端公告后不用杀进程, 切后台再回来就能看到.
    val context = LocalContext.current
    LaunchedEffect(context) {
        val lifecycleOwner = context as? LifecycleOwner ?: run {
            // 拿不到 Lifecycle (理论上不会) 时退回「进 App 拉一次」.
            if (System.currentTimeMillis() - AppPrefs.lastAnnouncementCheckAt() >= ANNOUNCEMENT_CHECK_INTERVAL_MS)
                checkAnnouncement()
            return@LaunchedEffect
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (System.currentTimeMillis() - AppPrefs.lastAnnouncementCheckAt() >= ANNOUNCEMENT_CHECK_INTERVAL_MS) {
                checkAnnouncement()
                AppPrefs.markAnnouncementChecked()
            }
        }
    }

    // 红色提醒: 用户 3 秒内不点就自动消失.
    LaunchedEffect(visible, errorMessage) {
        if (visible && errorMessage != null) {
            delay(3000)
            visible = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        content()

        // 公告横条 (成功): 小横条, 点击展开二级面板. 紧急公告走下面的全屏通知, 不再显示横条.
        AnimatedVisibility(
            visible = visible && announcement != null && !urgent,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            announcement?.let { item ->
                AnnouncementBanner(
                    title = item.title.ifBlank { "新公告" },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    large = item.level == "critical" || item.level == "warn",
                    onDismiss = { visible = false },
                    onClick = {
                        expanded = true
                        visible = false
                    },
                )
            }
        }

        // 公告横条 (失败): 红色提醒, 3 秒后自动消失.
        AnimatedVisibility(
            visible = visible && errorMessage != null,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            AnnouncementBanner(
                title = "无法获取公告，请检查网络",
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                large = false,
                isError = true,
                onDismiss = { visible = false },
                onClick = { visible = false },
            )
        }

        // 二级悬浮面板: 压暗原界面 + 居中卡片.
        if (expanded) {
            announcement?.let { item ->
                AnnouncementDetail(
                    announcement = item,
                    onDismiss = { expanded = false },
                )
            }
        }

        // 紧急公告: 全屏通知 (压暗整屏 + 居中大卡片), 点「我知道了」或返回键才消失.
        if (urgent) {
            announcement?.let { item ->
                UrgentAnnouncementNotice(
                    announcement = item,
                    onDismiss = {
                        // 这时候才写入「已读」: 用户没确认过的话, 下次启动继续提醒.
                        AppPrefs.markAnnouncementSeen(AnnouncementChecker.seenKey(item))
                        urgent = false
                    },
                )
            }
        }
    }
}

/** 顶部小横条: 圆角胶囊, 一行标题 + 关闭按钮. */
@Composable
private fun AnnouncementBanner(
    title: String,
    containerColor: Color,
    contentColor: Color,
    large: Boolean,
    isError: Boolean = false,
    onDismiss: () -> Unit,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(if (large) 24.dp else 20.dp),
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    role = Role.Button,
                    onClickLabel = "查看公告详情",
                    onClick = onClick,
                )
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isError) Icons.Filled.Warning else Icons.Filled.Info,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isError) FontWeight.Medium else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "关闭公告",
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** 二级悬浮公告: 半透明遮罩压暗原界面, 中间一张 40dp 圆角卡片. */
@Composable
private fun AnnouncementDetail(announcement: Announcement, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.48f))
            .clickable(
                role = Role.Button,
                onClickLabel = "关闭公告",
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            // 卡片自己消费点击, 避免点到卡片也关闭.
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                // 卡片自己消费点击 (空手势), 避免点卡片也把面板关掉.
                .pointerInput(Unit) { detectTapGestures(onTap = {}) },
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "公告",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "关闭",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = announcement.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                if (announcement.body.isNotBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = announcement.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
                if (!announcement.url.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = {
                            runCatching { uriHandler.openUri(announcement.url) }
                        }) {
                            Text("查看详情")
                        }
                    }
                }
            }
        }
    }
}

/**
 * 紧急公告: 全屏通知.
 *
 * <p>压暗整个界面, 中间一张大卡片: 红色「紧急公告」标签 + 标题 + 正文 (可滚动) + 「我知道了」.
 * 点卡片外的空白处不会关闭 (必须明确确认), 但返回键等同于点「我知道了」——避免把用户困住.
 */
@Composable
private fun UrgentAnnouncementNotice(announcement: Announcement, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current

    BackHandler { onDismiss() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            // 空白处点击不关闭: 紧急公告要点一次「我知道了」才算确认.
            .pointerInput(Unit) { detectTapGestures(onTap = {}) },
        contentAlignment = Alignment.Center,
    ) {
        Card(
            // 卡片自己消费点击, 避免事件穿透到下面的界面.
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .pointerInput(Unit) { detectTapGestures(onTap = {}) },
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "紧急公告",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = announcement.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                if (announcement.body.isNotBlank()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = announcement.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
                if (!announcement.url.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(onClick = {
                        runCatching { uriHandler.openUri(announcement.url) }
                    }) {
                        Text("查看详情")
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Text("我知道了")
                }
            }
        }
    }
}
