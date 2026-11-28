package com.boneink.picapica.network

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import android.util.Log
import com.boneink.picapica.BuildConfig
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PicaClient(
    override val config: SourceConfig,
    private val token: () -> String?,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false).build(),
    override val backoff: ApiBackoff = ApiBackoff(),
    private val imageQuality: () -> String = { "original" },
) : ComicSource {
    private class TransportTrace { @Volatile var address: String? = null }
    private val tracedHttp = http.newBuilder().eventListener(object : EventListener() {
        override fun connectionAcquired(call: Call, connection: Connection) {
            call.request().tag(TransportTrace::class.java)?.address = connection.route().socketAddress.address?.hostAddress
        }
    }).build()
    private val singleAttemptHttp = tracedHttp.newBuilder().retryOnConnectionFailure(false).build()
    private fun diagnosticFailure(failure: PicaException, diagnostic: ApiDiagnostic): PicaException = failure.withDiagnostic(diagnostic).also {
        if (BuildConfig.DEBUG) Log.w("PicaPicaApi", it.safeDetails())
    }
    private fun url(path: String, query: Map<String, String> = emptyMap()): HttpUrl =
        config.apiBase.newBuilder().addPathSegments(path).apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()

    private suspend fun request(
        path: String, body: JSONObject? = null, query: Map<String, String> = emptyMap(),
        authToken: String? = token(), singleAttempt: Boolean = false,
        payload: RequestBody? = body?.toString()?.toRequestBody("application/json; charset=UTF-8".toMediaType()),
        method: String = if (payload == null) "GET" else "POST",
    ): JSONObject {
        backoff.checkAllowed()
        val target = url(path, query)
        val trace = TransportTrace()
        val timestamp = (System.currentTimeMillis() / 1000).toString()
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val requestUri = target.encodedPath.removePrefix("/") + (target.encodedQuery?.let { "?$it" } ?: "")
        val builder = Request.Builder().url(target)
            .tag(TransportTrace::class.java, trace)
            .header("api-key", PicaProtocol.API_KEY)
            .header("accept", "application/vnd.picacomic.com.v1+json")
            .header("app-channel", "1")
            .header("time", timestamp).header("nonce", nonce)
            .header("signature", PicaProtocol.signature(requestUri, timestamp, nonce, method))
            .header("app-version", "2.2.1.3.3.4")
            .header("app-build-version", "45").header("app-platform", "android")
            .header("app-uuid", "defaultUuid").header("image-quality", imageQuality())
            .header("User-Agent", "okhttp/3.8.1")
        if (!authToken.isNullOrBlank()) builder.header("authorization", authToken)
        if (payload != null) builder.method(method, payload)
        val response = try { (if (singleAttempt) singleAttemptHttp else tracedHttp).newCall(builder.build()).await() }
        catch (e: AvatarReadException) { throw PicaException(PicaException.Kind.DATA, e.message.orEmpty()) }
        catch (e: IOException) {
            throw diagnosticFailure(PicaException(PicaException.Kind.NETWORK, "连接失败，请检查网络后重试"), ApiDiagnostic(path, trace.address, null, null, null))
        }
        response.use {
            val content = it.body?.source()?.apply { request(4L * 1024 * 1024 + 1) }
            if (content == null || content.buffer.size > 4L * 1024 * 1024) {
                throw PicaException(PicaException.Kind.DATA, "接口返回的数据无法读取")
            }
            val json = try { JSONObject(content.readUtf8()) } catch (e: Exception) {
                if (it.code == 429) JSONObject() else throw PicaException(PicaException.Kind.SERVICE, "服务暂时不可用（HTTP ${it.code}）", httpStatus = it.code)
            }
            val code = json.optInt("code", it.code)
            if (!it.isSuccessful || code != 200) {
                val failure = ApiFailure.parse(it.code, json, path == "auth/sign-in", it.header("Retry-After"), registering = path == "auth/register")
                failure.retryAfterSeconds?.let(backoff::blockFor)
                throw diagnosticFailure(failure, ApiDiagnostic(path, trace.address, it.handshake?.tlsVersion?.javaName,
                    it.protocol.toString(), it.header("Server-Time")?.toLongOrNull()?.minus(System.currentTimeMillis() / 1000)))
            }
            return json.optJSONObject("data") ?: JSONObject()
        }
    }

    override suspend fun signIn(account: String, password: String, captcha: String): String {
        val value = request("auth/sign-in", JSONObject().put("email", account).put("password", password), authToken = null)
            .optString("token")
        if (value.isBlank()) throw PicaException(PicaException.Kind.DATA, "登录响应缺少凭据")
        return value
    }
    override suspend fun profile(): UserProfile = parseUser(request("users/profile").getJSONObject("user"))
    override suspend fun checkInStatus(): DailyCheckIn {
        val punched = profile().punched ?: throw PicaException(PicaException.Kind.DATA, "签到状态暂时无法读取，请刷新后重试")
        return DailyCheckIn(punched, java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString())
    }
    override suspend fun checkIn(): DailyCheckIn {
        val before = checkInStatus()
        if (before.signed) return before
        request("users/punch-in", JSONObject(), singleAttempt = true)
        return checkInStatus().also {
            if (!it.signed) throw PicaException(PicaException.Kind.DATA, "签到结果尚未确认，请刷新签到状态后查看")
        }
    }
    override suspend fun register(form: Registration) {
        request("auth/register", form.body(), authToken = null, singleAttempt = true)
    }
    override suspend fun updateSlogan(slogan: String) {
        require(slogan.length <= 100) { "个性签名最多 100 字" }
        request("users/profile", JSONObject().put("slogan", slogan.trim()), singleAttempt = true, method = "PUT")
    }
    override suspend fun updateAvatar(avatar: AvatarUpload) {
        request("users/avatar", payload = avatar.asPicaJson(), singleAttempt = true, method = "PUT")
    }
    override suspend fun myComments(page: Int): RecentCommentResults {
        val value = request("users/my-comments", query = mapOf("page" to page.toString())).getJSONObject("comments")
        val rows = value.getJSONArray("docs").objects().map { o ->
            val comic = o.optJSONObject("_comic")
            val comicId = comic?.optString("_id")?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,128}")) }
            val hidden = o.optBoolean("hide")
            RecentComment(o.getString("_id"), if (hidden) "这条评论已隐藏" else o.optString("content"), o.optString("created_at"),
                o.optInt("likesCount").coerceAtLeast(0), replyCount(o), comicId,
                comic?.optString("title").orEmpty(), (o.optJSONObject("_parent")?.optString("_id") ?: o.optString("_parent")).takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,128}")) && it != "null" }, hidden, o.optBoolean("isLiked"))
        }
        return RecentCommentResults(rows, value.optInt("page", 1), value.optInt("pages", 1), value.optInt("total"))
    }
    private fun parseUser(o: JSONObject): UserProfile = UserProfile(
        o.optString("_id").ifBlank { o.optString("id") }, o.optString("name").ifBlank { "读者" },
        o.optJSONObject("avatar")?.let { avatar -> runCatching { media(avatar) }.getOrDefault("") }.orEmpty(),
        o.optString("slogan").takeUnless { it == "null" }.orEmpty(), o.optString("title").takeUnless { it == "null" }.orEmpty(),
        if (o.has("level") && !o.isNull("level")) o.optInt("level").coerceAtLeast(0) else null, if (o.has("exp") && !o.isNull("exp")) o.optLong("exp").coerceAtLeast(0) else null, o.optString("gender"),
        o.optString("created_at").takeUnless { it == "null" }.orEmpty(), o.optBoolean("verified"),
        punched = if (o.has("isPunched") && !o.isNull("isPunched")) o.optBoolean("isPunched") else null,
    )
    override suspend fun comics(page: Int): ComicResults = parseResults(request("comics", query = mapOf("s" to "dd", "page" to page.toString())).getJSONObject("comics"))
    override suspend fun categories(): List<ComicCategory> = request("categories").getJSONArray("categories").objects()
        .filter { !it.optBoolean("isWeb") && it.optBoolean("active", true) && it.optString("title").isNotBlank() }
        .map { ComicCategory(it.optString("_id").ifBlank { digest(it.getString("title").toByteArray()).take(16) }, it.getString("title"), it.optJSONObject("thumb")?.let(::media) ?: "") }
    override suspend fun category(title: String, sort: ComicSort, page: Int): ComicResults =
        parseResults(request("comics", query = mapOf("c" to title, "s" to sort.code, "page" to page.toString())).getJSONObject("comics"))
    override suspend fun ranking(period: RankingPeriod): List<Comic> = request("comics/leaderboard", query = mapOf("tt" to period.code, "ct" to "VC"))
        .getJSONArray("comics").objects().map(::parseComic)
    override suspend fun favourites(page: Int, sort: ComicSort): ComicResults =
        parseResults(request("users/favourite", query = mapOf("s" to sort.code, "page" to page.toString())).getJSONObject("comics"))
    override suspend fun toggleFavourite(id: String): Boolean = when (request("comics/${segment(id)}/favourite", JSONObject()).optString("action")) {
        "favourite" -> true
        "un_favourite", "unfavourite" -> false
        else -> comic(id).isFavourite
    }
    override suspend fun comments(comicId: String, page: Int): CommentResults =
        parseComments(request("comics/${segment(comicId)}/comments", query = mapOf("page" to page.toString())))
    override suspend fun replies(commentId: String, page: Int): CommentResults =
        parseComments(request("comments/${segment(commentId)}/childrens", query = mapOf("page" to page.toString())))
    override suspend fun postComment(comicId: String, content: String) {
        request("comics/${segment(comicId)}/comments", commentBody(content), singleAttempt = true)
    }
    override suspend fun postReply(commentId: String, content: String) {
        request("comments/${segment(commentId)}", commentBody(content), singleAttempt = true)
    }
    override suspend fun toggleCommentLike(commentId: String): Boolean = when (request("comments/${segment(commentId)}/like", JSONObject(), singleAttempt = true).optString("action")) {
        "like" -> true
        "unlike", "un_like" -> false
        else -> throw PicaException(PicaException.Kind.DATA, "点赞状态暂未确认，请刷新评论")
    }
    private fun commentBody(content: String): JSONObject {
        val text = content.trim()
        require(text.isNotEmpty()) { "请先写下评论" }
        require(text.length <= 1000) { "评论最多 1000 字" }
        return JSONObject().put("content", text)
    }
    private fun parseComments(data: JSONObject): CommentResults {
        val obj = data.getJSONObject("comments")
        val pinned = data.optJSONArray("topComments")?.objects()?.map { parseComment(it).copy(pinned = true) } ?: emptyList()
        return CommentResults(obj.getJSONArray("docs").objects().map(::parseComment), obj.optInt("page", 1),
            obj.optInt("pages", 1), obj.optInt("total"), pinned)
    }
    private fun replyCount(o: JSONObject): Int = (if (o.has("totalComments") && !o.isNull("totalComments"))
        o.optInt("totalComments") else o.optInt("commentsCount")).coerceAtLeast(0)
    private fun parseComment(o: JSONObject): ComicComment {
        val user = o.optJSONObject("_user")?.let(::parseUser)
        return ComicComment(o.getString("_id"), user?.name ?: "已注销读者",
            if (o.optBoolean("hide")) "这条评论已隐藏" else o.optString("content"), o.optString("created_at"),
            o.optInt("likesCount").coerceAtLeast(0), replyCount(o), o.optBoolean("isLiked"), user = user,
            parentId = (o.optJSONObject("_parent")?.optString("_id") ?: o.optString("_parent")).takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,128}")) && it != "null" }, hidden = o.optBoolean("hide"))
    }
    override suspend fun search(keyword: String, page: Int, sort: SearchSort, categories: Set<String>): ComicResults {
        val body = JSONObject().put("keyword", keyword).put("sort", sort.code)
        val values = categories.filter(String::isNotBlank).distinct().sorted()
        if (values.isNotEmpty()) body.put("categories", JSONArray(values))
        return parseResults(request("comics/advanced-search", body, mapOf("page" to page.toString())).getJSONObject("comics"))
    }
    override suspend fun comic(id: String): Comic = request("comics/${segment(id)}").let { data ->
        parseComic(data.getJSONObject("comic")).let { it.copy(isFavourite = data.optBoolean("isFavourite", it.isFavourite)) }
    }
    override suspend fun chapters(id: String): List<Chapter> {
        val all = mutableListOf<Chapter>()
        var page = 1
        do {
            val obj = request("comics/${segment(id)}/eps", query = mapOf("page" to page.toString())).getJSONObject("eps")
            obj.getJSONArray("docs").objects().forEach { all += Chapter(it.getString("_id"), it.getString("title"), it.getInt("order")) }
            val count = obj.optInt("pages", 1)
            page++
        } while (page <= count.coerceAtMost(1000))
        return all.distinctBy { it.order }.sortedBy { it.order }
    }
    override suspend fun pages(id: String, order: Int): List<PageImage> {
        val all = mutableListOf<PageImage>()
        var page = 1
        do {
            val obj = request("comics/${segment(id)}/order/$order/pages", query = mapOf("page" to page.toString())).getJSONObject("pages")
            obj.getJSONArray("docs").objects().forEach { all += PageImage(it.getString("_id"), all.size, media(it.getJSONObject("media"))) }
            val count = obj.optInt("pages", 1)
            page++
        } while (page <= count.coerceAtMost(1000))
        if (all.isEmpty()) throw PicaException(PicaException.Kind.DATA, "本章暂时没有可读取的图片")
        return all
    }
    private fun parseResults(obj: JSONObject) = ComicResults(obj.getJSONArray("docs").objects().map(::parseComic), obj.optInt("page", 1), obj.optInt("pages", 1))
    private fun parseComic(o: JSONObject) = Comic(o.getString("_id"), o.getString("title"), o.optString("author"),
        o.optJSONObject("thumb")?.let(::media) ?: "", o.optString("description"),
        labels(o, "tags"), o.optInt("epsCount"), o.optBoolean("finished"), o.optBoolean("allowDownload", true), o.optBoolean("isFavourite"), o.optBoolean("allowComment", true),
        categories = labels(o, "categories"), chineseTeam = o.optString("chineseTeam").takeUnless { it == "null" }.orEmpty(),
        aiGenerated = o.optBoolean("aiGenerated") || o.optBoolean("isAiGenerated"), completionKnown = o.has("finished") && !o.isNull("finished"),
        tagsAvailable = o.optJSONArray("tags") != null, categoriesAvailable = o.optJSONArray("categories") != null,
        pagesCount = o.optInt("pagesCount").coerceAtLeast(0), likes = count(o, "totalLikes", "likesCount"), views = count(o, "totalViews", "viewsCount"))
    private fun labels(o: JSONObject, key: String): List<String> = o.optJSONArray(key)?.let { a ->
        (0 until a.length()).mapNotNull { index -> (a.opt(index) as? String)?.trim()?.takeIf(String::isNotBlank) }.distinct()
    }.orEmpty()
    private fun count(o: JSONObject, vararg keys: String): Long? = keys.firstOrNull { o.has(it) && !o.isNull(it) }?.let { o.optLong(it).coerceAtLeast(0) }
    private fun media(o: JSONObject): String {
        val server = o.getString("fileServer")
        val path = o.getString("path")
        val base = server.toHttpUrl()
        val full = base.newBuilder().addPathSegment("static").addPathSegments(path.removePrefix("/")).build().toString()
        return config.validateMedia(full)
    }
    private fun segment(id: String): String {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) { "作品标识无效" }
        return id
    }
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
}

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (!continuation.isCancelled) continuation.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response, onCancellation = { _, value, _ -> value.close() })
        }
    })
}
