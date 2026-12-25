package nep.timeline.cirno.client

import android.os.SystemClock
import com.google.gson.JsonObject
import nep.timeline.cirno.BuildConfig
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 一条远程公告.
 *
 * <p>[level] 决定呈现方式: `critical` / `urgent` / `emergency` / `alert` / `high` 这类
 * **紧急**公告用全屏通知 (必须点「我知道了」才消失), 其余 (info / warn …) 只是顶部小横条.
 */
data class Announcement(
    /** 公告唯一标识; 换了这个 id 才算「有新公告」. */
    val id: String,
    val title: String,
    val body: String,
    /** info / warn / critical …: 决定呈现方式和配色. */
    val level: String,
    /** 可选的详情链接 (点击「查看详情」时打开浏览器). */
    val url: String?,
)

/**
 * 远程公告拉取.
 *
 * <p>地址是仓库根目录的 `announcement.json` (raw.githubusercontent 优先, 失败换 jsDelivr 镜像),
 * App 每次启动时在后台拉一次，**5 秒超时**：普通公告在顶部显示一条小横条，紧急公告
 * (见 [isUrgent]) 用全屏通知；拿不到就显示一条红色提醒（3 秒后自动消失），绝不阻塞界面.
 *
 * <p>服务端返回的 JSON 兼容几种常见形状（都只取第一条）：
 * ```json
 * { "id": "2026-12-05-1", "level": "info", "title": "标题", "body": "正文", "url": "https://…" }
 * { "announcements": [ { …同上… } ] }
 * [ { …同上… } ]
 * ```
 * `id` 缺省时用「标题+正文」的哈希兜底，保证同一条公告不会每次都当成新的.
 */
object AnnouncementChecker {
    /**
     * 公告地址: 仓库根目录的 `announcement.json` (和 `update.json` 同一套做法).
     *
     * <p>GitHub raw 在国内可能被拦, 失败后自动换 jsDelivr 镜像; 两个都拿不到才按
     * 「链接不到公告」处理 (顶部红色提醒条). 仓库里没有这个文件 (404) 时算「暂时没有公告」,
     * 不报错、不弹红条 —— 平时不发公告就保持空即可.
     */
    private val ENDPOINTS = listOf(
        "https://raw.githubusercontent.com/Sui090213/CirnoRecyclePlus/main/announcement.json",
        "https://cdn.jsdelivr.net/gh/Sui090213/CirnoRecyclePlus@main/announcement.json",
    )

    /** 总超时: 5 秒内拿不到 (含换备用地址) 就按「链接不到」处理. */
    private const val TIMEOUT_MS = 5000
    private const val MAX_BYTES = 64 * 1024

    /**
     * 算作「紧急公告」的 level 值.
     *
     * <p>紧急公告用全屏通知 (压暗整屏 + 居中大卡片, 点「我知道了」才消失), 其余走顶部小横条.
     * 服务端写 `critical` / `urgent` / `emergency` 都可以, 大小写不敏感.
     */
    private val URGENT_LEVELS = setOf("critical", "urgent", "emergency", "alert", "high")

    /** 这条公告是不是紧急公告 (决定全屏通知还是小横条). */
    fun isUrgent(level: String?): Boolean {
        return level != null && level.trim().lowercase() in URGENT_LEVELS
    }

    /**
     * 公告去重键: `id + level + 内容指纹`.
     *
     * <p>只按 id 去重时, 服务端改了标题 / 正文 / level 但忘了改 id, 客户端会当成「同一条」
     * 而永远不再提示 (自测公告时经常踩到). 现在内容变了就算新公告; 内容没变的话,
     * 每次启动仍然是同一条, 不会重复弹.
     */
    fun seenKey(announcement: Announcement): String {
        val fingerprint = (
            announcement.title + "\u0000" + announcement.body + "\u0000" +
                (announcement.url ?: "")
            ).hashCode()
        return announcement.id + "@" + announcement.level + "@" + fingerprint
    }

    sealed class Result {
        /** 拿到了公告. */
        data class Available(val announcement: Announcement) : Result()

        /** 服务器正常响应, 但没有公告 (或公告被 enabled=false 关掉). */
        data object Empty : Result()

        /** 超时 / 网络错误 / 返回内容不是预期格式. */
        data class Failed(val message: String) : Result()
    }

    /**
     * 拉取公告. 必须在 IO 线程调用 (内部是阻塞的 HttpURLConnection).
     */
    fun fetch(): Result {
        var lastError = "公告服务不可用"
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS

        for (endpoint in ENDPOINTS) {
            val remaining = (deadline - SystemClock.elapsedRealtime()).toInt()
            if (remaining <= 0)
                break
            val text = try {
                request(endpoint, remaining)
            } catch (notFound: HttpStatusException) {
                // 404: 仓库里还没放 announcement.json, 属于「暂时没有公告」, 不是错误.
                if (notFound.code == 404)
                    return Result.Empty
                lastError = "公告服务返回 HTTP " + notFound.code
                continue
            } catch (throwable: Throwable) {
                lastError = throwable.message ?: throwable.javaClass.simpleName
                continue
            } ?: run {
                lastError = "公告服务返回了错误状态"
                continue
            }

            val announcement = runCatching { parse(text) }.getOrNull()
                ?: return if (text.isBlank()) Result.Empty else Result.Failed("公告格式不正确")
            if (announcement.id.isEmpty())
                return Result.Empty
            return Result.Available(announcement)
        }

        return Result.Failed(lastError)
    }

    private fun request(url: String, timeoutMs: Int): String? {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", "CirnoRecyclePlus/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", "application/json, text/plain, */*")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299)
                throw HttpStatusException(code)
            val bytes = connection.inputStream.use { readLimited(it, MAX_BYTES) }
            if (bytes.isEmpty())
                return null
            return String(bytes, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (output.size() < maxBytes) {
            val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
            if (read <= 0)
                break
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    /** 解析公告 JSON; 拿不到标题时返回 null (当成格式不正确). */
    internal fun parse(json: String): Announcement? {
        val root = runCatching { JsonParser.parseString(json) }.getOrNull() ?: return null
        val objectValue = when {
            root.isJsonArray ->
                root.asJsonArray.firstOrNull { it.isJsonObject }?.asJsonObject
            root.isJsonObject -> unwrap(root.asJsonObject)
            else -> null
        } ?: return null

        // enabled=false: 服务端把公告关掉时, 客户端应当什么都不显示 (不是报错).
        val enabled = runCatching {
            objectValue.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean
        }.getOrNull()
        if (enabled == false)
            return Announcement(id = "", title = "", body = "", level = "", url = null)

        fun str(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
            runCatching {
                objectValue.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        }

        val title = str("title", "name", "subject") ?: return null
        val body = str("body", "content", "message", "text").orEmpty()
        val level = (str("level", "type", "severity") ?: "info").lowercase()
        val url = str("url", "link", "href")
        val id = str("id", "version", "code", "key") ?: (title + body).hashCode().toString()
        return Announcement(id = id, title = title, body = body, level = level, url = url)
    }

    /** 兼容 `{"announcements":[…]} / {"data":{…}}` 这类包装. */
    private fun unwrap(obj: JsonObject): JsonObject? {
        for (key in listOf("announcements", "items", "data", "list")) {
            val value = obj.get(key) ?: continue
            if (value.isJsonArray)
                return value.asJsonArray.firstOrNull { it.isJsonObject }?.asJsonObject
            if (value.isJsonObject)
                return value.asJsonObject
        }
        return obj
    }


}


/** 服务端返回了非 2xx 状态码 (用它区分 404「没公告」和真正的网络错误). */
private class HttpStatusException(val code: Int) : Exception("HTTP $code")
