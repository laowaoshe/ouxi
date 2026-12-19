package app.ouxi.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class SoundCloudPagingSource<T : Any>(
    private val first: HttpUrl,
    private val client: OkHttpClient,
    private val accessToken: suspend () -> String,
    private val decode: (JSONObject) -> T
) : PagingSource<String, T>() {
    private val visited = mutableSetOf<String>()

    // Курсоры однонаправленные: обновление начинается с первой страницы.
    override fun getRefreshKey(state: PagingState<String, T>): String? = null

    override suspend fun load(params: LoadParams<String>): LoadResult<String, T> {
        try {
            var url = params.key?.let { checked(first, it) } ?: first
            val pending = mutableSetOf<String>()
            while (true) {
                check(url.toString() !in visited && pending.add(url.toString())) {
                    "Цикл пагинации SoundCloud"
                }
                val token = accessToken().also { require(it.isNotBlank()) }
                val request = Request.Builder()
                    .url(checked(first, url.toString()))
                    .header("Accept", "application/json")
                    .header("Authorization", "OAuth $token")
                    .build()
                val page = client.newCall(request).readPage()
                val collection = page.getJSONArray("collection")
                val items = List(collection.length()) { index ->
                    decode(collection.getJSONObject(index))
                }
                val next = if (page.isNull("next_href")) null else {
                    page.getString("next_href").takeIf { it.isNotBlank() }
                        ?.let { checked(url, it) }
                }
                check(next == null || (next.toString() !in visited && next.toString() !in pending)) {
                    "Повторный next_href"
                }
                if (items.isNotEmpty() || next == null) {
                    // Не отмечаем страницы до успеха, чтобы retry повторял весь запрос.
                    visited.addAll(pending)
                    return LoadResult.Page(items, prevKey = null, nextKey = next?.toString())
                }
                url = next
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return LoadResult.Error(failure)
        }
    }

    private fun checked(base: HttpUrl, href: String): HttpUrl {
        val url = requireNotNull(base.resolve(href)) { "Некорректный next_href" }
        require(url.isHttps && url.host == "api.soundcloud.com" && url.port == 443 &&
            url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
        return url
    }

    private suspend fun Call.readPage(): JSONObject = suspendCancellableCoroutine { result ->
        result.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = result.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val page = try {
                    response.use {
                        if (!it.isSuccessful) throw IOException("SoundCloud HTTP ${it.code}")
                        JSONObject(requireNotNull(it.body).string())
                    }
                } catch (failure: Exception) {
                    result.resumeWithException(failure)
                    return
                }
                result.resume(page)
            }
        })
    }
}
