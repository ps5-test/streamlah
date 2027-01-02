package com.moviesstreaming

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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

/** A league in ESPN's soccer list. */
@Serializable data class FootballLeague(val id: String = "", val slug: String = "", val name: String = "")

/** One side of a match, as ESPN gives it. */
@Serializable data class FootballTeam(val name: String = "", val logo: String = "", val score: String = "", val home: Boolean = false)

/** One match of the day, with the league it is in and how it stands (pre, in, post). */
@Serializable data class FootballMatch(
    val id: String = "", val leagueId: String = "", val leagueSlug: String = "", val leagueName: String = "Football",
    val start: String = "", val state: String = "pre", val status: String = "", val clock: String = "", val detail: String = "",
    val home: FootballTeam = FootballTeam(), val away: FootballTeam = FootballTeam(), val broadcasts: List<String> = emptyList(),
)

/** The five leagues pinned before the person chooses their own. */
val FOOTBALL_TOP5 = listOf("eng.1", "esp.1", "ita.1", "ger.1", "fra.1")

/** The same five, known without asking ESPN (ids as ESPN uses them for the league in a match's uid). */
val FOOTBALL_FALLBACK_LEAGUES = listOf(
    FootballLeague("700", "eng.1", "English Premier League"),
    FootballLeague("740", "esp.1", "Spanish LALIGA"),
    FootballLeague("730", "ita.1", "Italian Serie A"),
    FootballLeague("720", "ger.1", "German Bundesliga"),
    FootballLeague("710", "fra.1", "French Ligue 1"),
)

private const val FOOTBALL_SCOREBOARD = "https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard"
private const val FOOTBALL_LEAGUES = "https://site.web.api.espn.com/apis/site/v2/leagues/dropdown?sport=soccer&limit=500"
private const val FOOTBALL_FILE = "football-matches.json"
private const val FOOTBALL_LEAGUES_FILE = "football-leagues.json"
private const val FOOTBALL_FRESH = 30_000L
private const val FOOTBALL_LEAGUES_FRESH = 7L * 24 * 3600 * 1000

private val footballJson = Json { ignoreUnknownKeys = true }
private fun JsonObject.ft(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
private fun JsonObject.arr(k: String): JsonArray = this[k] as? JsonArray ?: JsonArray(emptyList())

/** ESPN's soccer leagues, as its dropdown answers: id, slug and name. */
fun parseEspnLeagues(text: String): List<FootballLeague> = runCatching {
    footballJson.parseToJsonElement(text).jsonObject.arr("leagues").mapNotNull { el ->
        val o = el as? JsonObject ?: return@mapNotNull null
        val slug = o.ft("slug") ?: return@mapNotNull null
        FootballLeague(o.ft("id").orEmpty(), slug, o.ft("name") ?: slug)
    }.filter { it.slug.isNotBlank() }.distinctBy { it.slug }.sortedBy { it.name.lowercase() }
}.getOrDefault(emptyList())

/** Today's matches from ESPN's all-soccer scoreboard, with league names taken from [leagues] where they are known. */
fun parseEspnScoreboard(text: String, leagues: List<FootballLeague> = FOOTBALL_FALLBACK_LEAGUES): List<FootballMatch> = runCatching {
    val root = footballJson.parseToJsonElement(text).jsonObject
    val byId = leagues.filter { it.id.isNotBlank() }.associateBy { it.id }
    root.arr("events").mapNotNull { el ->
        val e = el as? JsonObject ?: return@mapNotNull null
        val uid = e.ft("uid").orEmpty()
        val leagueId = Regex("~l:([^~]+)").find(uid)?.groupValues?.get(1).orEmpty()
        val comp = e.arr("competitions").firstOrNull() as? JsonObject
        val alt = comp?.ft("altGameNote").orEmpty()
        val league = byId[leagueId] ?: leagues.firstOrNull { it.name.equals(alt, true) }
        val slug = league?.slug ?: if (leagueId.isNotBlank()) "id:$leagueId" else alt.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "other" }
        val name = league?.name ?: alt.ifEmpty { "Football" }
        val st = e.obj("status"); val ty = st?.obj("type")
        val state = ty?.ft("state") ?: "pre"
        val detail = ty?.ft("shortDetail") ?: ty?.ft("detail") ?: ty?.ft("description") ?: ""
        val status = ty?.ft("description") ?: detail
        val clock = st?.ft("displayClock") ?: ""
        fun side(which: String): FootballTeam {
            val c = comp?.arr("competitors").orEmpty().mapNotNull { it as? JsonObject }.firstOrNull { it.ft("homeAway") == which }
            val team = c?.obj("team")
            val logo = team?.ft("logo") ?: (team?.arr("logos")?.firstOrNull() as? JsonObject)?.ft("href").orEmpty()
            return FootballTeam(team?.ft("displayName") ?: team?.ft("name") ?: which, logo, c?.ft("score").orEmpty(), which == "home")
        }
        val home = side("home"); val away = side("away")
        val start = e.ft("date").orEmpty()
        val broadcasts = comp?.arr("broadcasts").orEmpty().flatMap { b ->
            (b as? JsonObject)?.arr("names").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        }.filter { it.isNotBlank() }.distinct()
        FootballMatch(
            id = e.ft("id") ?: uid.ifEmpty { "$slug|${home.name}|${away.name}|$start" },
            leagueId = leagueId, leagueSlug = slug, leagueName = name, start = start, state = state, status = status,
            clock = clock, detail = detail, home = home, away = away, broadcasts = broadcasts,
        )
    }.filter { (it.home.name.isNotBlank() || it.away.name.isNotBlank()) && it.state != "post" }
}.getOrDefault(emptyList())

/** Matches in the order Home shows them: live first, then upcoming; finished matches are never shown. Followed leagues before the rest. */
fun orderFootball(matches: List<FootballMatch>, following: Set<String>, onlyFollowing: Boolean = false): List<FootballMatch> {
    fun rank(state: String) = if (state == "in") 0 else 1
    return matches.asSequence().filter { it.state != "post" && (!onlyFollowing || it.leagueSlug in following) }
        .sortedWith(compareBy<FootballMatch> { rank(it.state) }.thenBy { if (it.leagueSlug in following) 0 else 1 }.thenBy { it.start })
        .toList()
}

private val FOOTBALL_STOP = setOf("fc", "cf", "afc", "sc", "club", "football", "soccer", "the", "and", "de", "la", "le", "el", "al", "at", "vs", "v", "of", "team", "women", "u21", "u23", "reserves", "academy", "county", "united")
private val FOOTBALL_ALIASES = mapOf(
    "manchester united" to listOf("man utd", "man united", "manchester utd", "mun"),
    "manchester city" to listOf("man city", "mci"),
    "wolverhampton" to listOf("wolves"),
    "tottenham" to listOf("spurs", "tottenham hotspur"),
    "newcastle" to listOf("newcastle united", "nufc"),
    "nottingham forest" to listOf("nottm forest", "forest"),
    "real madrid" to listOf("madrid", "rma"),
    "barcelona" to listOf("barca", "barça", "fc barcelona"),
    "atletico madrid" to listOf("atletico", "atl madrid"),
    "bayern" to listOf("bayern munich", "bayern munchen", "fc bayern"),
    "borussia dortmund" to listOf("dortmund", "bvb"),
    "paris saint" to listOf("psg", "paris sg", "paris saint-germain"),
    "inter" to listOf("internazionale", "inter milan"),
    "ac milan" to listOf("milan"),
    "juventus" to listOf("juve"),
    "al nassr" to listOf("nassr"),
    "al hilal" to listOf("hilal"),
    "al ittihad" to listOf("ittihad"),
    "al ahli" to listOf("ahli"),
)

private fun teamWords(name: String): List<String> {
    val lower = name.lowercase().replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
    if (lower.isEmpty()) return emptyList()
    val out = LinkedHashSet<String>()
    out += lower
    out += lower.split(' ').filter { it.length >= 4 && it !in FOOTBALL_STOP }
    for ((key, aliases) in FOOTBALL_ALIASES) if (lower.contains(key) || key.contains(lower)) out += aliases
    return out.filter { it.isNotBlank() }.take(8)
}

/** The words a live channel's name or group can hold when it is showing [m]: the teams, their other names, and the league. */
fun footballKeywords(m: FootballMatch): List<String> {
    val out = LinkedHashSet<String>()
    out += teamWords(m.home.name); out += teamWords(m.away.name)
    val league = m.leagueName.lowercase()
    out += league
    out += league.split(' ').filter { it.length >= 5 && it !in FOOTBALL_STOP }
    out += FOOTBALL_ALIASES.entries.filter { league.contains(it.key) }.flatMap { it.value }
    return out.filter { it.length >= 3 }.distinct()
}

/** How strongly a channel's name/group/playlist looks like it is showing [m]; 0 when it says nothing of the match. */
fun footballChannelScore(m: FootballMatch, text: String): Int {
    val low = text.lowercase()
    val teams = (teamWords(m.home.name) + teamWords(m.away.name)).distinct()
    var teamScore = 0
    for (k in teams) if (k.length >= 3 && low.contains(k)) teamScore += if (k.contains(' ') || k.length >= 8) 5 else 2
    for (k in listOf(m.home.name.lowercase(), m.away.name.lowercase())) if (k.length >= 3 && low.contains(k)) teamScore += 4
    val league = m.leagueName.lowercase()
    var leagueScore = 0
    if (league.length >= 4 && low.contains(league)) leagueScore += 2
    for (w in league.split(' ').filter { it.length >= 5 && it !in FOOTBALL_STOP }) if (low.contains(w)) leagueScore += 1
    // Only a team says this channel is for this match; a league alone is a weaker sign (the group "Football").
    return teamScore * 10 + leagueScore
}

/** Live channels that mention this match, best matches first. */
fun footballChannels(m: FootballMatch, channels: List<Channel>): List<Channel> {
    if (channels.isEmpty()) return emptyList()
    return channels.map { c -> c to footballChannelScore(m, listOf(c.title.name, c.group, c.from).filter { it.isNotBlank() }.joinToString(" ")) }
        .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }.distinctBy { it.title.key }
}

@Serializable private data class FootballMatchFile(val at: Long = 0, val matches: List<FootballMatch> = emptyList(), val day: Int = 0)
@Serializable private data class FootballLeagueFile(val at: Long = 0, val leagues: List<FootballLeague> = emptyList())

/** Milliseconds of an ESPN ISO time, or 0 when unreadable. */
private fun parseStart(s: String): Long {
    if (s.length < 19 || 'T' !in s) return 0L
    val date = s.substring(0, 10).split('-').mapNotNull { it.toIntOrNull() }
    if (date.size != 3) return 0L
    val time = s.substring(11, 19).split(':').mapNotNull { it.toIntOrNull() }
    if (time.size != 3) return 0L
    val day = epochDay(date[0], date[1], date[2])
    return day.toLong() * 86_400_000L + time[0] * 3_600_000L + time[1] * 60_000L + time[2] * 1000L
}

/** Today's football from ESPN, cached on the device so Home paints at once and still shows yesterday's card offline. */
class FootballFeed(private val store: Store) {
    var matches by mutableStateOf<List<FootballMatch>>(emptyList()); private set
    var leagues by mutableStateOf<List<FootballLeague>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var updatedAt by mutableStateOf(0L); private set
    private var loaded = false
    private var leaguesAt = 0L
    private var job: Job? = null
    private val json = Json { ignoreUnknownKeys = true }

    val allLeagues: List<FootballLeague> get() = leagues.ifEmpty { FOOTBALL_FALLBACK_LEAGUES }
    fun followed(): List<String> = store.prefs.extras.footballLeagues ?: FOOTBALL_TOP5
    fun followedLeagues(): List<FootballLeague> {
        val all = allLeagues
        return followed().map { slug -> all.firstOrNull { it.slug == slug } ?: FootballLeague("", slug, slug) }
    }
    fun ordered(onlyFollowing: Boolean = false): List<FootballMatch> = orderFootball(matches, followed().toSet(), onlyFollowing)

    fun refresh(force: Boolean = false) {
        if (job?.isActive == true) return
        val now = store.platform.now()
        if (!loaded && !force) loaded = false
        job = store.scope.launch {
            loading = true
            try {
                if (!loaded) {
                    runCatching { store.platform.read(FOOTBALL_FILE) }.getOrNull()?.let { text ->
                        runCatching { json.decodeFromString<FootballMatchFile>(text) }.getOrNull()?.let { f ->
                            val today = localDay(store.platform.now())
                            if (matches.isEmpty() && (f.day == today || f.matches.any { it.state == "in" || it.state == "pre" && localDay(parseStart(it.start)) == today })) {
                                matches = f.matches.filter { it.state != "post" && localDay(parseStart(it.start)) == today }
                            }
                            if (updatedAt == 0L) updatedAt = f.at
                        }
                    }
                    runCatching { store.platform.read(FOOTBALL_LEAGUES_FILE) }.getOrNull()?.let { text ->
                        runCatching { json.decodeFromString<FootballLeagueFile>(text) }.getOrNull()?.let { f ->
                            if (leagues.isEmpty()) leagues = f.leagues
                            leaguesAt = f.at
                        }
                    }
                    loaded = true
                }
                if (!force && updatedAt > 0 && store.platform.now() - updatedAt in 0..FOOTBALL_FRESH) return@launch
                var fetchedLeagues = leagues
                if (fetchedLeagues.isEmpty() || store.platform.now() - leaguesAt > FOOTBALL_LEAGUES_FRESH) {
                    runCatching { withTimeout(20_000) { store.platform.fetch(FOOTBALL_LEAGUES) } }.getOrNull()?.let { text ->
                        val parsed = parseEspnLeagues(text)
                        if (parsed.isNotEmpty()) {
                            fetchedLeagues = parsed; leagues = parsed; leaguesAt = store.platform.now()
                            runCatching { store.platform.write(FOOTBALL_LEAGUES_FILE, json.encodeToString(FootballLeagueFile(leaguesAt, parsed))) }
                        }
                    }
                }
                if (fetchedLeagues.isEmpty()) fetchedLeagues = FOOTBALL_FALLBACK_LEAGUES
                val now = store.platform.now()
                val day = localDay(now)
                val (y, m, d) = civil(day)
                val date = (y * 10000 + m * 100 + d).toString()
                // The all-soccer endpoint without a date answers mostly with yesterday's finished games: ask for today explicitly.
                val text = runCatching { withTimeout(20_000) { store.platform.fetch("$FOOTBALL_SCOREBOARD?dates=$date") } }.getOrNull()
                if (text != null) {
                    val parsed = parseEspnScoreboard(text, fetchedLeagues).filter { localDay(parseStart(it.start)) == day || it.start.isBlank() }
                    matches = parsed
                    updatedAt = store.platform.now()
                    error = null
                    runCatching { store.platform.write(FOOTBALL_FILE, json.encodeToString(FootballMatchFile(updatedAt, parsed, day))) }
                } else if (matches.isEmpty()) {
                    error = tr("Football scores couldn't load")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (matches.isEmpty()) error = t.message ?: tr("Football scores couldn't load")
            } finally {
                loading = false
            }
        }
    }
}
