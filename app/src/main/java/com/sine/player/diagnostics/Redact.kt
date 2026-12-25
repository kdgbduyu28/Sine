package com.sine.player.diagnostics

/**
 * Cuts web and share addresses in logs down to the server's name. Stream URLs carry logins and
 * tokens (in the query, before the @, or for many IPTV providers in the path itself), and a saved
 * log is meant to be passed on.
 */
object Redact {
    private val address = Regex("""\b([a-zA-Z][a-zA-Z0-9+.-]*)://([^\s/?#"'<>]*)([^\s"'<>]*)""")

    fun urls(text: String): String = address.replace(text) { m ->
        val (scheme, authority, rest) = m.destructured
        if (scheme.equals("file", ignoreCase = true)) m.value
        else "$scheme://${authority.substringAfterLast('@')}" + if (rest.length > 1) "/…" else rest
    }
}
