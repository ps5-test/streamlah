package com.moviesstreaming

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.io.encoding.Base64

/** An HTML page taken apart, as Jsoup does (Ksoup on an iPhone): its nodes are the platform's own, given as they are. */
interface AidokuDom {
    fun parse(html: String, base: String, fragment: Boolean): Any
    /** 1 node, 2 text, 3 data, 4 comment, 5 element, 7 document. */
    fun kind(n: Any): Int
    /** Null where the query isn't one. */
    fun select(n: Any, query: String): List<Any>?
    fun selectFirst(n: Any, query: String): Any?
    fun children(n: Any): List<Any>
    fun childNodes(n: Any): List<Any>
    fun siblings(n: Any, nodes: Boolean): List<Any>
    fun parent(n: Any): Any?
    fun next(n: Any, nodes: Boolean): Any?
    fun previous(n: Any, nodes: Boolean): Any?
    fun text(n: Any): String
    fun untrimmedText(n: Any): String
    fun ownText(n: Any): String
    fun data(n: Any): String
    fun html(n: Any): String
    fun outerHtml(n: Any): String
    fun attr(n: Any, key: String): String
    fun hasAttr(n: Any, key: String): Boolean
    fun hasClass(n: Any, name: String): Boolean
    fun className(n: Any): String
    fun id(n: Any): String
    fun tagName(n: Any): String
    fun baseUri(n: Any): String
    /** Changes: "text", "html", "prepend", "append", "attr" ([b] its value), "removeAttr", "addClass", "removeClass", "remove". */
    fun change(n: Any, how: String, a: String, b: String): Boolean
    fun escape(text: String): String
    fun unescape(text: String): String
    /** A date [text] read by [format] (Unicode's patterns, as Swift's DateFormatter), in [locale] (none: English) and [zone] ("current" this device's): seconds, or null. */
    fun date(text: String, format: String, locale: String?, zone: String?): Double?
}

/** What an Aidoku source's host gives it: the web as the app's scripts have it, pages taken apart, and its settings kept. */
/** [clear]: a site's check passed in the app's browser (Cloudflare's), the headers that go past it; null where there is none. */
class AidokuWorld(val fetch: suspend (JsonObject) -> String, val dom: AidokuDom, val keep: (Map<String, String>) -> Unit, val log: (String) -> Unit = {},
    val clear: (suspend (String) -> Map<String, String>?)? = null)

/** One Aidoku source run; the WebAssembly runtime is not bundled in this cast-focused build. */
internal class AidokuHost(wasm: ByteArray, private val id: String, prefs: Map<String, String>, private val world: AidokuWorld) {
    private val kept = HashMap(prefs)
    fun prefs(p: Map<String, String>) { kept.clear(); kept.putAll(p) }
    var partial: ((ByteArray) -> Unit)? = null
    init { throw EngineError(tr("{1} could not be installed", id)) }
    fun has(name: String): Boolean = false
    fun <T> call(name: String, args: List<Any?>, read: (PostcardIn) -> T): T = throw EngineError(tr("{1} could not be installed", id))
    fun requestOf(rid: Int): Pair<String?, Map<String, String>>? = null
}
