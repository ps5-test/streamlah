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
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** A TMDB film returned by the new-films query, with the day it came out. */
data class NewFilm(val title: Title, val released: String?)

/** One card of Home's New movies: the title, where it came from, and every provider that has it. */
@Serializable @Immutable data class MovieFeedItem(
    val title: Title, val provider: String, val providerKey: String, val released: String? = null,
    val providers: List<String> = emptyList(), val imdb: String? = null, val tmdbId: String? = null,
    val ratings: MovieRatings? = null, /** True once every rating site has been asked for this title (so a cached card isn't asked again). */
    val rated: Boolean = false,
)

/** A source Home's movie feed can draw from: TMDB, an enabled catalog add-on, or an installed movie extension. */
@Immutable data class MovieProvider(val key: String, val name: String, val kind: String)

@Serializable private data class MovieFeedFile(val at: Long = 0, val items: List<MovieFeedItem> = emptyList())

private const val FEED_FILE = "movie-feed-v2.json"
private const val FEED_FRESH = 10L * 60 * 1000
private val movieJson = Json { ignoreUnknownKeys = true }
private fun JsonObject.ms(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
private fun JsonObject.marr(k: String): JsonArray = this[k] as? JsonArray ?: JsonArray(emptyList())

private fun normalizeTitle(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

private fun feedKeys(item: MovieFeedItem): List<String> {
    val out = ArrayList<String>()
    item.imdb?.let { if (it.startsWith("tt")) out += it }
    item.title.url.takeIf { it.startsWith("movie|tt") }?.removePrefix("movie|")?.let { out += it }
    item.tmdbId?.let { out += "tmdb:$it" }
    if (item.title.source == TMDB) item.title.url.removePrefix("movie/").takeIf { it.all(Char::isDigit) && it.isNotEmpty() }?.let { out += "tmdb:$it" }
    val year = item.released?.take(4)?.toIntOrNull() ?: item.title.year
    val name = normalizeTitle(item.title.name)
    if (name.isNotEmpty()) out += "name:$name|${year ?: ""}"
    return out.distinct()
}

private fun dateKey(item: MovieFeedItem): String =
    item.released?.take(10)?.takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }
        ?: item.title.year?.let { "$it-00-00" } ?: ""

/** Merges all providers' items, one per film (IMDb id, then TMDB id, then name and year), newest first; undated last in provider order. */
fun mergeMovies(all: List<MovieFeedItem>): List<MovieFeedItem> {
    val out = ArrayList<MovieFeedItem>(); val index = HashMap<String, Int>()
    for (item in all) {
        val keys = feedKeys(item)
        val hit = keys.firstNotNullOfOrNull { index[it] }
        if (hit != null) {
            val old = out[hit]
            val merged = old.copy(
                providers = (old.providers + item.providers + item.provider).filter { it.isNotBlank() }.distinct(),
                released = old.released ?: item.released,
                imdb = old.imdb ?: item.imdb,
                tmdbId = old.tmdbId ?: item.tmdbId,
                ratings = mergeRatings(old.ratings, item.ratings),
                rated = old.rated || item.rated,
            )
            out[hit] = merged
            for (k in feedKeys(merged)) index.putIfAbsent(k, hit)
        } else {
            val i = out.size
            out += item
            for (k in keys) index.putIfAbsent(k, i)
        }
    }
    return out.sortedWith(compareByDescending<MovieFeedItem> { dateKey(it) })
}

/** The chip a card wears: the streaming source if there is one, else the provider that listed it. */
fun MovieFeedItem.providerLabel(): String {
    val names = (providers + provider).filter { it.isNotBlank() }.distinct()
    // A Stremio add-on's long name ("AIOStreams | Free HTTP (No Torrents)") is shortened to the source itself on a poster.
    val streaming = names.filter { it != "TMDB" }.map { it.substringBefore(" | ").trim() }.filter { it.isNotBlank() }.distinct()
    return when {
        streaming.isEmpty() -> "TMDB"
        streaming.size == 1 -> streaming[0]
        else -> streaming[0] + " +" + (streaming.size - 1)
    }
}

private fun feedPct(of10: Double): String = "${(of10 * 10).toInt()}%"
private fun feedScoreText(of10: Double): String = ((of10 * 10).toInt() / 10.0).toString()

private data class ParsedMeta(val title: Title, val released: String?, val imdb: String?, val tmdbId: String?)

private fun parseFeedMetas(text: String, sourceId: String): List<ParsedMeta> = runCatching {
    movieJson.parseToJsonElement(text).jsonObject.marr("metas").mapNotNull { el ->
        val m = el as? JsonObject ?: return@mapNotNull null
        val type = m.ms("type") ?: "movie"
        if (!type.equals("movie", true) && !type.equals("film", true)) return@mapNotNull null
        val name = m.ms("name") ?: return@mapNotNull null
        val id = m.ms("id") ?: m.ms("imdb_id") ?: return@mapNotNull null
        val imdb = m.ms("imdb_id") ?: id.takeIf { it.startsWith("tt") }
        val tmdb = m.ms("moviedb_id") ?: m.ms("tmdb_id")
        val released = m.ms("released")?.takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").containsMatchIn(it) }?.take(10)
        val year = m.ms("releaseInfo")?.take(4)?.toIntOrNull() ?: released?.take(4)?.toIntOrNull() ?: m.ms("year")?.take(4)?.toIntOrNull()
        val score = m.ms("imdbRating")?.toDoubleOrNull()
        val poster = m.ms("poster")
        ParsedMeta(Title(name, "movie|$id", sourceId, poster, null, "Movie", year, score), released, imdb, tmdb)
    }
}.getOrDefault(emptyList())

private fun movieCatalogs(a: Addon): List<AddonCatalog> {
    val listed = a.catalogs.filter { it.type == "movie" && !it.needs }
    val extra = if (a.browses) CINEMETA_ROWS.filter { it.type == "movie" } else emptyList()
    val all = (listed + extra).distinctBy { (it.at ?: a.base) + it.type + it.id }.toMutableList()
    if (a.base.contains("cinemeta", true) || all.any { it.at == CINEMETA }) {
        if (all.none { it.id == "year" }) all += AddonCatalog("movie", "year", "New", at = CINEMETA)
    }
    return all.distinctBy { (it.at ?: a.base) + it.type + it.id }.take(6)
}

private fun isMovieExtension(s: Source): Boolean =
    s.addon == null && !s.sky && s.server == null && !s.novel && !s.myo && !s.vega && s.manga == null && s.hasMainPage &&
        (s.types.isEmpty() || s.types.any { it.equals("Movie", true) || it.equals("Film", true) })

/**
 * Home's newest films, gathered from every enabled source: TMDB (built in, no add-on needed) first, all catalog add-ons next,
 * then the movie extensions installed (StreamPlay, AllMovieLand and any added later). Kept to disk so the grid paints at once.
 */
class MovieFeed(private val store: Store) {
    var items by mutableStateOf<List<MovieFeedItem>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var updatedAt by mutableStateOf(0L); private set
    private var loaded = false
    private var job: Job? = null
    private val json = Json { ignoreUnknownKeys = true }

    /** All sources there are to draw from right now; changes as add-ons and extensions are added, turned off or removed. */
    fun providers(): List<MovieProvider> {
        val out = ArrayList<MovieProvider>()
        if (store.explore.hasKey) out += MovieProvider("tmdb", "TMDB", "tmdb")
        for (a in store.saved.addons) if (!a.off && !a.setUpFirst && movieCatalogs(a).isNotEmpty()) out += MovieProvider("addon:${a.base}", a.name, "addon")
        for (ins in store.saved.installed) if (!ins.off && (store.adult || !ins.info.forAdults)) {
            for (s in ins.sources) if (isMovieExtension(s)) out += MovieProvider("ext:${s.id}", s.name, "ext")
        }
        return out.distinctBy { it.key }
    }

    fun refresh(force: Boolean = false) {
        if (job?.isActive == true) return
        job = store.scope.launch {
            loading = true
            try {
                if (!loaded) {
                    runCatching { store.platform.read(FEED_FILE) }.getOrNull()?.let { text ->
                        runCatching { json.decodeFromString<MovieFeedFile>(text) }.getOrNull()?.let { f ->
                            if (items.isEmpty()) items = f.items
                            if (updatedAt == 0L) updatedAt = if (f.items.take(60).any { !it.rated }) 0L else f.at
                        }
                    }
                    loaded = true
                }
                if (!force && updatedAt > 0 && store.platform.now() - updatedAt in 0..FEED_FRESH) return@launch
                val off = store.prefs.extras.movieOff
                val enabled = providers().filter { it.key !in off }
                if (enabled.isEmpty()) {
                    items = emptyList(); updatedAt = store.platform.now(); error = null
                    runCatching { store.platform.write(FEED_FILE, json.encodeToString(MovieFeedFile(updatedAt, emptyList()))) }
                    return@launch
                }
                val collected = ArrayList<MovieFeedItem>()
                if (enabled.any { it.key == "tmdb" }) {
                    val films = runCatching { withTimeout(25_000) { store.explore.newestFilms(2) } }.getOrDefault(emptyList())
                    collected += films.map { f ->
                        val seed = f.title.score?.takeIf { it > 0 }?.let { MovieRatings(tmdb = feedPct(it)) }
                        MovieFeedItem(f.title, "TMDB", "tmdb", f.released, listOf("TMDB"), tmdbId = f.title.url.removePrefix("movie/").takeIf { id -> id.all(Char::isDigit) }, ratings = seed)
                    }
                }
                val addonItems = coroutineScope {
                    enabled.filter { it.kind == "addon" }.map { p ->
                        val addon = store.saved.addons.firstOrNull { "addon:${it.base}" == p.key } ?: return@map null
                        async(Dispatchers.Default) { runCatching { withTimeout(25_000) { addonItems(addon, p) } }.getOrDefault(emptyList()) }
                    }.filterNotNull().awaitAll().flatten()
                }
                collected += addonItems
                val extItems = coroutineScope {
                    enabled.filter { it.kind == "ext" }.map { p ->
                        val source = store.source(p.key.removePrefix("ext:")) ?: return@map null
                        async(Dispatchers.Default) { runCatching { withTimeout(35_000) { extensionItems(source, p) } }.getOrDefault(emptyList()) }
                    }.filterNotNull().awaitAll().flatten()
                }
                collected += extItems
                val merged = mergeMovies(collected)
                updatedAt = store.platform.now()
                error = if (merged.isEmpty() && collected.isEmpty()) tr("New movies couldn't load") else null
                if (merged.isNotEmpty()) {
                    val old = items.associateBy { it.title.key }
                    items = merged
                    val rated = enrichRatings(merged, old)
                    items = rated
                    runCatching { store.platform.write(FEED_FILE, json.encodeToString(MovieFeedFile(updatedAt, rated))) }
                } else if (items.isEmpty()) {
                    runCatching { store.platform.write(FEED_FILE, json.encodeToString(MovieFeedFile(updatedAt, emptyList()))) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (items.isEmpty()) error = t.message ?: tr("New movies couldn't load")
            } finally {
                loading = false
            }
        }
    }

    /** Shows every source's own score at once, then loads IMDb, RT, Popcornmeter and Metacritic for the grid in small batches. */
    private suspend fun enrichRatings(list: List<MovieFeedItem>, known: Map<String, MovieFeedItem>): List<MovieFeedItem> {
        val out = list.map { item ->
            val old = known[item.title.key]
            item.copy(ratings = mergeRatings(item.ratings, old?.ratings), rated = item.rated || old?.rated == true)
        }.toMutableList()
        items = out.toList()
        // Home shows at most 60 New movies; enrich all of those, and keep the cache updated after every batch.
        val need = out.withIndex().filter { !it.value.rated }.take(60)
        if (need.isEmpty()) return out.toList()
        var pos = 0
        while (pos < need.size) {
            val chunk = need.subList(pos, minOf(pos + 6, need.size)); pos += chunk.size
            val got = coroutineScope {
                chunk.map { (i, item) ->
                    async(Dispatchers.Default) { i to runCatching { fetchFeedRatings(store, item) }.getOrNull() }
                }.awaitAll()
            }
            for ((i, r) in got) out[i] = out[i].copy(ratings = mergeRatings(r, out[i].ratings), rated = true)
            items = out.toList()
            runCatching { store.platform.write(FEED_FILE, json.encodeToString(MovieFeedFile(updatedAt, out.toList()))) }
        }
        return out.toList()
    }

    private suspend fun addonItems(a: Addon, p: MovieProvider): List<MovieFeedItem> {
        val sourceId = store.sources.firstOrNull { it.addon == a.base }?.id ?: "stremio/${a.name}"
        val out = ArrayList<MovieFeedItem>()
        for (c in movieCatalogs(a)) {
            val base = (c.at ?: a.base).trimEnd('/')
            val text = runCatching { store.platform.fetch("$base/catalog/${c.type}/${c.id}.json") }.getOrNull() ?: continue
            for (m in parseFeedMetas(text, sourceId)) {
                val score = m.title.score?.takeIf { it > 0 }
                val seed = when {
                    score == null -> null
                    m.imdb != null -> MovieRatings(imdb = feedScoreText(score))
                    else -> MovieRatings(score = feedScoreText(score))
                }
                out += MovieFeedItem(m.title, p.name, p.key, m.released, listOf(p.name), imdb = m.imdb, tmdbId = m.tmdbId, ratings = seed)
            }
        }
        return out
    }

    private suspend fun extensionItems(source: Source, p: MovieProvider): List<MovieFeedItem> {
        val rows = runCatching { store.rowsFor(source) }.getOrDefault(emptyList())
        val out = ArrayList<MovieFeedItem>()
        for (r in rows) for (t in r.items) {
            val type = t.type
            if (type != null && !type.equals("Movie", true) && !type.equals("Film", true)) continue
            if (t.name.isBlank()) continue
            val tmdb = tmdbIdFromUrl(t.url)
            val imdb = imdbIdFromUrl(t.url)
            val score = t.score?.takeIf { it > 0 }
            val seed = when {
                score == null -> null
                tmdb != null -> MovieRatings(tmdb = feedPct(score))
                imdb != null -> MovieRatings(imdb = feedScoreText(score))
                else -> MovieRatings(score = feedScoreText(score))
            }
            out += MovieFeedItem(t, p.name, p.key, released = null, providers = listOf(p.name), imdb = imdb, tmdbId = tmdb, ratings = seed)
        }
        return out
    }
}
