package com.moviesstreaming

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The three rating badges a poster is allowed to show; each is null when that site has no score. */
@Serializable @Immutable data class MovieRatings(val imdb: String? = null, val rt: String? = null, val metacritic: String? = null) {
    val none: Boolean get() = imdb.isNullOrBlank() && rt.isNullOrBlank() && metacritic.isNullOrBlank()
}

private const val OMDB_KEY = "trilogy"

private fun JsonObject.pstr(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && !it.equals("N/A", true) }

/** Reads OMDb's answer into IMDb / Rotten Tomatoes / Metacritic values only. */
fun parseOmdbRatings(text: String): MovieRatings? = runCatching {
    val o = Json.parseToJsonElement(text) as? JsonObject ?: return@runCatching null
    if (o.pstr("Response")?.equals("False", true) == true) return@runCatching null
    var imdb: String? = null
    var rt: String? = null
    var mc: String? = null
    (o["Ratings"] as? JsonArray)?.forEach { el ->
        val r = el as? JsonObject ?: return@forEach
        val source = r.pstr("Source") ?: return@forEach
        val value = r.pstr("Value") ?: return@forEach
        when {
            source.contains("Internet Movie", true) -> imdb = value.substringBefore('/').trim()
            source.contains("Rotten Tomatoes", true) -> rt = value.substringBefore('/').trim().let { if (it.endsWith('%')) it else "$it%" }
            source.contains("Metacritic", true) -> mc = value.substringBefore('/').trim()
        }
    }
    val plainImdb = o.pstr("imdbRating")?.substringBefore('/')?.trim()
    MovieRatings(imdb = imdb ?: plainImdb, rt = rt, metacritic = mc).takeIf { !it.none }
}.getOrNull()

private fun urlEnc(s: String): String = buildString {
    for (b in s.encodeToByteArray()) {
        val c = b.toInt() and 0xff
        if (c < 128 && ((c.toChar().isLetterOrDigit()) || c.toChar() in "-_.~")) append(c.toChar())
        else append('%').append(c.toString(16).uppercase().padStart(2, '0'))
    }
}

/** Asks OMDb for one title's ratings; null when it has none or the request fails. Series are asked as series so TV scores are found. */
suspend fun lookupRatings(store: Store, name: String, year: Int?, imdb: String?, series: Boolean = false): MovieRatings? {
    val byId = !imdb.isNullOrBlank() && imdb.startsWith("tt")
    val query = if (byId) "i=$imdb" else "t=${urlEnc(name)}" + (year?.let { "&y=$it" } ?: "") + (if (series) "&type=series" else "&type=movie")
    val text = withTimeoutOrNull(9_000) { runCatching { store.platform.fetch("https://www.omdbapi.com/?apikey=$OMDB_KEY&$query") }.getOrNull() } ?: return null
    return parseOmdbRatings(text)
}

@Serializable private data class PopularFile(val at: Long = 0, val items: List<MovieFeedItem> = emptyList())
private const val POPULAR_FILE = "popular-movies-v2.json"
private const val POPULAR_FRESH = 10L * 60 * 1000

private fun parseTmdbPopular(text: String, kind: String): List<MovieFeedItem> = runCatching {
    val root = Json.parseToJsonElement(text) as? JsonObject ?: return@runCatching emptyList()
    val results = root["results"] as? JsonArray ?: return@runCatching emptyList()
    results.mapNotNull { el ->
        val o = el as? JsonObject ?: return@mapNotNull null
        val id = (o["id"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return@mapNotNull null
        val name = (o["title"] as? JsonPrimitive)?.contentOrNull ?: (o["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val date = (o["release_date"] as? JsonPrimitive)?.contentOrNull ?: (o["first_air_date"] as? JsonPrimitive)?.contentOrNull
        val year = date?.take(4)?.toIntOrNull()
        val posterPath = (o["poster_path"] as? JsonPrimitive)?.contentOrNull
        val poster = posterPath?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/w342$it" }
        val type = if (kind == "movie") "Movie" else "TvSeries"
        val title = Title(name, "$kind/$id", TMDB, poster, null, type, year, null)
        MovieFeedItem(title, "TMDB", "tmdb", date?.take(10), listOf("TMDB"), tmdbId = if (kind == "movie") id.toString() else null)
    }
}.getOrDefault(emptyList())

/** Home's Popular Movies & Series: TMDB's popular movies and shows with IMDb / RT / Metacritic ratings. */
class PopularFeed(private val store: Store) {
    var items by mutableStateOf<List<MovieFeedItem>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var updatedAt by mutableStateOf(0L); private set
    private var loaded = false
    private var job: Job? = null
    private val json = Json { ignoreUnknownKeys = true }
    private val enrichGate = Semaphore(4)

    private val apiKey get() = store.saved.keys.tmdb.ifEmpty { TrackerIds.tmdb }

    fun refresh(force: Boolean = false) {
        if (job?.isActive == true) return
        job = store.scope.launch {
            loading = true
            try {
                if (!loaded) {
                    runCatching { store.platform.read(POPULAR_FILE) }.getOrNull()?.let { text ->
                        runCatching { json.decodeFromString<PopularFile>(text) }.getOrNull()?.let { f ->
                            if (items.isEmpty()) items = f.items
                            if (updatedAt == 0L) updatedAt = f.at
                        }
                    }
                    loaded = true
                }
                if (!force && updatedAt > 0 && store.platform.now() - updatedAt in 0..POPULAR_FRESH) return@launch
                val key = apiKey
                if (key.isEmpty()) {
                    if (items.isEmpty()) error = tr("Popular movies couldn't load")
                    return@launch
                }
                val base = "https://api.themoviedb.org/3"
                val fetched = coroutineScope {
                    val movie = async(Dispatchers.Default) {
                        (1..2).mapNotNull { page ->
                            runCatching { withTimeout(25_000) { store.platform.fetch("$base/movie/popular?api_key=$key&language=en-US&page=$page") } }.getOrNull()
                        }.flatMap { parseTmdbPopular(it, "movie") }
                    }
                    val tv = async(Dispatchers.Default) {
                        (1..2).mapNotNull { page ->
                            runCatching { withTimeout(25_000) { store.platform.fetch("$base/tv/popular?api_key=$key&language=en-US&page=$page") } }.getOrNull()
                        }.flatMap { parseTmdbPopular(it, "tv") }
                    }
                    movie.await() to tv.await()
                }
                // Mix movies and TV series one after the other so the shelf really has both; one entry per title.
                val merged = buildList {
                    val (movies, shows) = fetched
                    for (i in 0 until maxOf(movies.size, shows.size)) {
                        movies.getOrNull(i)?.let(::add)
                        shows.getOrNull(i)?.let(::add)
                    }
                }.distinctBy { it.title.key }.take(48)
                if (merged.isNotEmpty()) {
                    val rated = enrich(merged)
                    items = rated
                    updatedAt = store.platform.now()
                    error = null
                    runCatching { store.platform.write(POPULAR_FILE, json.encodeToString(PopularFile(updatedAt, rated))) }
                } else if (items.isEmpty()) {
                    error = tr("Popular movies couldn't load")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (items.isEmpty()) error = t.message ?: tr("Popular movies couldn't load")
            } finally {
                loading = false
            }
        }
    }

    /** Carries ratings already known; asks OMDb only for the first ones without them. */
    private suspend fun enrich(list: List<MovieFeedItem>): List<MovieFeedItem> {
        val known = items.associateBy { it.title.key }
        val first = list.map { item -> item.copy(ratings = item.ratings ?: known[item.title.key]?.ratings) }
        val need = first.mapIndexed { i, it -> i to it }.filter { it.second.ratings == null }.take(24)
        if (need.isEmpty()) return first
        val fetched = coroutineScope {
            need.map { (i, item) ->
                async(Dispatchers.Default) {
                    enrichGate.withPermit {
                        runCatching { lookupRatings(store, item.title.name, item.title.year ?: item.released?.take(4)?.toIntOrNull(), item.imdb, series = item.title.type == "TvSeries") }.getOrNull()
                    }.let { i to it }
                }
            }.awaitAll()
        }
        val out = first.toMutableList()
        for ((i, r) in fetched) if (r != null) out[i] = out[i].copy(ratings = r)
        return out
    }
}
