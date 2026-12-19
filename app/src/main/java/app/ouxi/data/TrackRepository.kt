package app.ouxi.data

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import kotlinx.coroutines.flow.Flow
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.json.JSONObject

data class Track(
    val urn: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val artworkUrl: String?,
    val access: String?
)

data class Playlist(
    val urn: String,
    val title: String,
    val owner: String,
    val artworkUrl: String?
)

class TrackRepository(
    private val config: PagingConfig,
    private val accessToken: suspend () -> String
) {
    private val client = OkHttpClient.Builder().followRedirects(false).build()

    init {
        require(config.maxSize == PagingConfig.MAX_SIZE_UNBOUNDED) {
            "Для односторонних курсоров нельзя удалять предыдущие страницы"
        }
    }

    fun search(query: String) = feed(route("tracks"), ::track, query)

    fun searchPlaylists(query: String) = feed(route("playlists"), ::playlist, query)

    fun artistTracks(userUrn: String) =
        feed(route("users", userUrn, "tracks"), ::track)

    fun artistReposts(userUrn: String) =
        feed(route("users", userUrn, "reposts", "tracks"), ::track)

    fun artistPlaylists(userUrn: String) =
        feed(route("users", userUrn, "playlists"), ::playlist)

    fun repostedPlaylists(userUrn: String) =
        feed(route("users", userUrn, "reposts", "playlists"), ::playlist)

    fun playlistTracks(playlistUrn: String) =
        feed(route("playlists", playlistUrn, "tracks"), ::track)

    private fun route(vararg segments: String) = HttpUrl.Builder()
        .scheme("https").host("api.soundcloud.com").apply {
            segments.forEach {
                require(it.isNotBlank() && it != "." && it != "..")
                addPathSegment(it)
            }
        }.addQueryParameter("linked_partitioning", "true")

    private fun <T : Any> feed(
        builder: HttpUrl.Builder,
        decode: (JSONObject) -> T,
        query: String? = null
    ): Flow<PagingData<T>> {
        if (query != null) {
            require(query.isNotBlank())
            builder.addQueryParameter("q", query.trim())
        }
        val first = builder.build()
        return Pager(config) {
            SoundCloudPagingSource(first, client, accessToken, decode)
        }.flow
    }

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else getString(key).takeIf { it.isNotBlank() }

    private fun JSONObject.urn(kind: String) = text("urn") ?: "soundcloud:$kind:${getString("id")}"

    private fun track(json: JSONObject) = Track(
        urn = json.urn("tracks"),
        title = json.getString("title"),
        artist = json.optJSONObject("publisher_metadata")?.text("artist")
            ?: json.getJSONObject("user").getString("username"),
        durationMs = json.getLong("duration"),
        artworkUrl = json.text("artwork_url"),
        access = json.text("access")
    )

    private fun playlist(json: JSONObject) = Playlist(
        urn = json.urn("playlists"),
        title = json.getString("title"),
        owner = json.getJSONObject("user").getString("username"),
        artworkUrl = json.text("artwork_url")
    )
}
