package com.sine.player.livetv

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class Channel(
    /** Stable within Sine: source id + tvg-id/number/name. */
    val id: String,
    val name: String,
    val number: String?,
    val group: String?,
    val logo: String?,
    val url: String,
    /** XMLTV channel id (tvg-id) used to match the guide. */
    val guideId: String?,
    val sourceId: String,
    /** Headers the provider requires (User-Agent, Referer…), from `url|…` or #EXTVLCOPT. */
    val headers: Map<String, String> = emptyMap(),
    /** Replay of past programmes, when the provider offers it. */
    val catchup: CatchUp? = null,
)

data class Programme(
    val channel: String,
    val startMs: Long,
    val endMs: Long,
    val title: String,
    val subtitle: String? = null,
    val description: String? = null,
    /** The server's programme id (Jellyfin/Emby), needed to schedule a server recording. */
    val id: String? = null,
) {
    fun isOn(now: Long) = now in startMs until endMs
}

data class M3uPlaylist(val channels: List<Channel>, val guideUrl: String?)

/** Extended M3U as used by IPTV providers: `#EXTINF:-1 tvg-id=".." tvg-logo=".." group-title="..",Name`. */
object M3u {
    private val address = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.+")
    private val attribute = Regex("""([\w-]+)="([^"]*)"""")

    fun parse(text: String, sourceId: String): M3uPlaylist {
        var guideUrl: String? = null
        var playlistDefaults: Map<String, String> = emptyMap()
        val channels = mutableListOf<Channel>()
        var info: String? = null
        var group: String? = null
        val vlcOptions = mutableMapOf<String, String>()
        val ids = mutableMapOf<String, Int>()
        text.removePrefix("\uFEFF").lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("#EXTM3U") -> {
                    val attrs = attribute.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    guideUrl = (attrs["url-tvg"] ?: attrs["x-tvg-url"])?.split(',')?.firstOrNull()?.trim()?.ifEmpty { null }
                    playlistDefaults = attrs
                }
                line.startsWith("#EXTINF") -> info = line
                line.startsWith("#EXTGRP:") -> group = line.substringAfter(':').trim()
                line.startsWith("#EXTVLCOPT:") -> {
                    val option = line.substringAfter(':')
                    val value = option.substringAfter('=', "").trim()
                    when (option.substringBefore('=').trim().lowercase()) {
                        "http-user-agent" -> vlcOptions["User-Agent"] = value
                        "http-referrer", "http-referer" -> vlcOptions["Referer"] = value
                        "http-origin" -> vlcOptions["Origin"] = value
                    }
                }
                line.isEmpty() || line.startsWith("#") -> Unit
                // An error page or other junk isn't a channel.
                !address.matches(line) -> Unit
                else -> {
                    val extinf = info.orEmpty()
                    val attrs = attribute.findAll(extinf).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    val name = displayName(extinf).ifEmpty { attrs["tvg-name"].orEmpty() }.ifEmpty { line.substringAfterLast('/') }
                    val number = attrs["tvg-chno"] ?: attrs["channel-number"]
                    val guideId = attrs["tvg-id"]?.ifEmpty { null }
                    val base = "$sourceId:" + (guideId ?: number ?: name)
                    val count = ids.merge(base, 1, Int::plus)!!
                    val (url, kodiHeaders) = splitKodi(line)
                    channels += Channel(
                        id = if (count == 1) base else "$base#$count",
                        name = name,
                        number = number?.ifEmpty { null },
                        group = (attrs["group-title"] ?: group)?.ifEmpty { null },
                        logo = attrs["tvg-logo"]?.ifEmpty { null },
                        url = url,
                        guideId = guideId,
                        sourceId = sourceId,
                        headers = vlcOptions + kodiHeaders,
                        catchup = CatchUp.from(attrs, playlistDefaults),
                    )
                    info = null
                    group = null
                    vlcOptions.clear()
                }
            }
        }
        return M3uPlaylist(channels, guideUrl)
    }

    /** Kodi's `url|User-Agent=Foo&Referer=http%3A%2F%2Fbar` → bare URL + headers. */
    fun splitKodi(line: String): Pair<String, Map<String, String>> {
        val bar = line.indexOf('|')
        if (bar < 0) return line to emptyMap()
        val headers = line.substring(bar + 1).split('&').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null else part.substring(0, eq).trim() to decode(part.substring(eq + 1)).trim()
        }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }.toMap()
        return line.substring(0, bar) to headers
    }

    /** A stray % in one channel's header shouldn't cost the whole playlist. */
    private fun decode(value: String) = runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    /** The display name follows the first comma outside quotes (names may contain commas). */
    fun displayName(extinf: String): String {
        var quoted = false
        extinf.forEachIndexed { i, c ->
            if (c == '"') quoted = !quoted
            if (c == ',' && !quoted) return extinf.substring(i + 1).trim()
        }
        return ""
    }
}

/** XMLTV guide data, streamed so a large multi-day guide doesn't have to fit in memory as text. */
object Xmltv {
    /** [complete] is false when the file broke off or was malformed part-way; what came before is kept. */
    data class Guide(val names: Map<String, List<String>>, val programmes: List<Programme>, val complete: Boolean = true)

    private val offset = Regex("""([+-])(\d{2}):?(\d{2})?""")

    private val withZone = ThreadLocal.withInitial { SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US) }
    private val utc = ThreadLocal.withInitial { SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") } }

    /** "20261020183000 +0800" (zone optional, UTC assumed; seconds optional; "+08:00", "Z" and no space also occur). */
    fun parseTime(text: String): Long? {
        val trimmed = text.trim()
        val leading = trimmed.takeWhile { it.isDigit() }
        // Need at least a full date; otherwise padding turns junk into year 0.
        if (leading.length < 8) return null
        val digits = leading.padEnd(14, '0').take(14)
        val given = trimmed.substring(leading.length).trim()
        val zone = offset.matchEntire(given)?.let { it.groupValues[1] + it.groupValues[2] + it.groupValues[3].ifEmpty { "00" } }
            ?: if (given.equals("Z", ignoreCase = true)) "" else given
        return runCatching {
            if (zone.isNotEmpty()) withZone.get()!!.parse("$digits $zone")!!.time else utc.get()!!.parse(digits)!!.time
        }.getOrNull()
    }

    /** Keeps programmes that overlap [fromMs, toMs]. */
    fun parse(input: InputStream, fromMs: Long, toMs: Long): Guide {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)
        val names = mutableMapOf<String, MutableList<String>>()
        val programmes = mutableListOf<Programme>()
        var channelId: String? = null
        var programme: Triple<String, Long, Long>? = null
        var title: String? = null
        var subtitle: String? = null
        var description: String? = null
        val complete = runCatching {
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "channel" -> channelId = parser.getAttributeValue(null, "id")
                        "display-name" -> channelId?.let { id -> names.getOrPut(id) { mutableListOf() } += text(parser) }
                        "programme" -> {
                            val start = parser.getAttributeValue(null, "start")?.let(::parseTime)
                            val stop = parser.getAttributeValue(null, "stop")?.let(::parseTime)
                            val channel = parser.getAttributeValue(null, "channel")
                            programme = if (start != null && channel != null) Triple(channel, start, stop ?: (start + 30 * 60_000)) else null
                            title = null
                            subtitle = null
                            description = null
                        }
                        "title" -> if (programme != null && title == null) title = text(parser)
                        "sub-title" -> if (programme != null && subtitle == null) subtitle = text(parser)
                        "desc" -> if (programme != null && description == null) description = text(parser)
                    }
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "channel" -> channelId = null
                        "programme" -> {
                            programme?.let { (channel, start, end) ->
                                if (end > fromMs && start < toMs) programmes += Programme(channel, start, end, title ?: "No information", subtitle, description)
                            }
                            programme = null
                        }
                    }
                }
            }
        }.isSuccess
        return Guide(names, programmes, complete)
    }

    /** The current element's text, tolerating markup inside it (nextText() would give up on the whole file). */
    private fun text(parser: XmlPullParser): String {
        val text = StringBuilder()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.TEXT -> text.append(parser.text.orEmpty())
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return text.toString().trim()
    }

    fun normalize(name: String) = name.lowercase(Locale.US).replace(Regex("""\b(hd|fhd|uhd|4k|sd)\b"""), "").replace(Regex("""[^\p{L}\p{N}]+"""), "")
}
