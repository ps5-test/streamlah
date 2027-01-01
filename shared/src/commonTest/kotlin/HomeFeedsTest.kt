package com.moviesstreaming

import kotlin.test.*

class HomeFeedsTest {
    @Test fun parsesLeagues() {
        val text = """{"leagues":[{"id":"700","slug":"eng.1","name":"English Premier League"},{"id":"740","slug":"esp.1","name":"Spanish LALIGA"},{"slug":"eng.1","name":"Duplicate"}]}"""
        val l = parseEspnLeagues(text)
        assertEquals(listOf("eng.1", "esp.1"), l.map { it.slug })
        assertEquals("700", l.first { it.slug == "eng.1" }.id)
        assertTrue(parseEspnLeagues("not json").isEmpty())
    }

    @Test fun parsesScoreboardAndNamesLeague() {
        val text = """{"events":[{
            "id":"42","uid":"s:600~l:700~e:42","date":"2027-01-01T15:00Z",
            "status":{"displayClock":"67'","type":{"state":"in","description":"In Progress","shortDetail":"67'"}},
            "competitions":[{"altGameNote":"English Premier League","broadcasts":[{"names":["Sky Sports"]}],"competitors":[
                {"homeAway":"home","score":"2","team":{"displayName":"Arsenal","logo":"https://a/ars.png"}},
                {"homeAway":"away","score":"1","team":{"displayName":"Chelsea","logo":"https://a/che.png"}}
            ]}]
        }]}"""
        val m = parseEspnScoreboard(text, FOOTBALL_FALLBACK_LEAGUES).single()
        assertEquals("42", m.id)
        assertEquals("eng.1", m.leagueSlug)
        assertEquals("English Premier League", m.leagueName)
        assertEquals("in", m.state)
        assertEquals("67'", m.clock)
        assertEquals("Arsenal", m.home.name)
        assertEquals("2", m.home.score)
        assertEquals("Chelsea", m.away.name)
        assertEquals(listOf("Sky Sports"), m.broadcasts)
        assertTrue(parseEspnScoreboard("{}").isEmpty())
    }

    @Test fun ordersLiveThenUpcomingThenFinishedWithFollowedFirst() {
        fun m(id: String, state: String, slug: String, start: String) = FootballMatch(id = id, leagueSlug = slug, leagueName = "L", start = start, state = state)
        val all = listOf(
            m("done", "post", "eng.1", "2027-01-01T10:00Z"),
            m("other-pre", "pre", "other.1", "2027-01-01T12:00Z"),
            m("top-pre", "pre", "eng.1", "2027-01-01T18:00Z"),
            m("top-live", "in", "eng.1", "2027-01-01T14:00Z"),
            m("other-live", "in", "other.1", "2027-01-01T13:00Z"),
        )
        val order = orderFootball(all, setOf("eng.1")).map { it.id }
        assertEquals(listOf("top-live", "other-live", "top-pre", "other-pre"), order)
        assertEquals(listOf("top-live", "top-pre"), orderFootball(all, setOf("eng.1"), true).map { it.id })
    }

    @Test fun findsChannelsForAMatch() {
        fun c(name: String, group: String = "") = Channel(Title(name, "live/$name", LIVE), group, "pl", "Playlist")
        val match = FootballMatch(home = FootballTeam("Manchester United"), away = FootballTeam("Chelsea"), leagueName = "English Premier League")
        val channels = listOf(c("Sky Sports Football", "Football"), c("beIN Sports", "Sport"), c("Man Utd TV", "Club"), c("Goal Rush", "Football"))
        val found = footballChannels(match, channels).map { it.title.name }
        assertEquals(listOf("Man Utd TV"), found)
        assertTrue(footballKeywords(match).contains("man utd"))
        assertTrue(footballChannelScore(match, "Goal Rush Football") < footballChannelScore(match, "Man Utd TV"))
    }

    @Test fun readsOmdbRatingsOnly() {
        val text = """{"Response":"True","imdbRating":"8.8","Ratings":[{"Source":"Internet Movie Database","Value":"8.8/10"},{"Source":"Rotten Tomatoes","Value":"87%"},{"Source":"Metacritic","Value":"74/100"}]}"""
        assertEquals(MovieRatings("8.8", "87%", "74"), parseOmdbRatings(text))
        assertNull(parseOmdbRatings("""{"Response":"False"}"""))
    }

    @Test fun dropsFinishedMatchesFromScoreboard() {
        val text = """{"events":[{"id":"1","date":"2027-01-01T15:00Z","status":{"type":{"state":"post","description":"Full Time"}},"competitions":[{"competitors":[{"homeAway":"home","score":"2","team":{"displayName":"Arsenal"}},{"homeAway":"away","score":"1","team":{"displayName":"Chelsea"}}]}]}]}"""
        assertTrue(parseEspnScoreboard(text).isEmpty())
    }

    @Test fun mergesMoviesAndPicksNewest() {
        fun item(name: String, provider: String, key: String, released: String? = null, imdb: String? = null, tmdb: String? = null, year: Int? = null) =
            MovieFeedItem(Title(name, "movie|${imdb ?: tmdb ?: name}", "src", year = year), provider, key, released, listOf(provider), imdb, tmdb)
        val merged = mergeMovies(listOf(
            item("Old Film", "TMDB", "tmdb", "2024-01-01", tmdb = "10"),
            item("New Film", "TMDB", "tmdb", "2026-12-30", tmdb = "20"),
            item("New Film", "StreamPlay", "ext:1", imdb = "tt123", tmdb = "20"),
            item("Undated", "Cinemeta", "addon:c", null, year = 2025),
        ))
        assertEquals(listOf("New Film", "Undated", "Old Film"), merged.map { it.title.name })
        val new = merged.first()
        assertEquals(listOf("TMDB", "StreamPlay"), new.providers)
        assertEquals("tt123", new.imdb)
        assertEquals("StreamPlay", new.providerLabel())
        assertEquals("TMDB", merged.last().providerLabel())
    }
}
