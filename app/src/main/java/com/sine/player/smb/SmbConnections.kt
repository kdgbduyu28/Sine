package com.sine.player.smb

import android.net.Uri
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.sine.player.data.SmbServer
import com.sine.player.data.SmbServers
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/** An `smb://host[:port]/share/dir/file` URI split into parts; [path] uses SMB backslashes. */
data class SmbLocation(val host: String, val port: Int, val share: String, val path: String) {
    companion object {
        fun parse(uri: Uri): SmbLocation {
            val segments = uri.pathSegments
            require(uri.scheme == "smb" && !uri.host.isNullOrEmpty() && segments.isNotEmpty()) {
                "Not an SMB share URI: $uri"
            }
            return SmbLocation(
                host = uri.host!!,
                port = if (uri.port > 0) uri.port else SMBClient.DEFAULT_PORT,
                share = segments.first(),
                path = segments.drop(1).joinToString("\\"),
            )
        }
    }
}

/**
 * Keeps one authenticated session per share and reuses it for browsing and playback.
 * smbj sessions handle concurrent requests, so the player's video and subtitle loaders can share one.
 */
class SmbConnections(private val servers: SmbServers) {

    private val client = SMBClient(
        SmbConfig.builder()
            // Android's built-in BouncyCastle lacks MD4, which NTLM needs.
            .withSecurityProvider(BCSecurityProvider())
            .withMultiProtocolNegotiate(true)
            .withTimeout(30, TimeUnit.SECONDS)
            .withSoTimeout(30, TimeUnit.SECONDS)
            .withReadBufferSize(READ_SIZE)
            .build(),
    )

    private val shares = HashMap<String, DiskShare>()

    /** Runs [block] against the share in [location], reconnecting once if the cached session died. */
    fun <T> withShare(location: SmbLocation, block: (DiskShare) -> T): T {
        val server = servers.forUri(location.host, location.share)
        var used: DiskShare? = null
        return try {
            block(share(location, server).also { used = it })
        } catch (e: Exception) {
            // The session is fine when only the file isn't; closing it would cut off whatever is playing from it.
            if (e is SMBApiException && isAboutTheFile(e.status.name)) throw e
            evict(location, used)
            block(share(location, server))
        }
    }

    /** Connects with explicit credentials, used by "Test connection" before a server is saved. */
    fun test(server: SmbServer): Int {
        val location = SmbLocation.parse(Uri.parse(server.rootUri))
        val share = connect(location, server)
        try {
            return share.list("").count { it.fileName != "." && it.fileName != ".." }
        } finally {
            runCatching { share.close() }
        }
    }

    fun openFile(share: DiskShare, path: String): File = share.openFile(
        path,
        EnumSet.of(AccessMask.GENERIC_READ),
        null,
        SMB2ShareAccess.ALL,
        SMB2CreateDisposition.FILE_OPEN,
        null,
    )

    @Synchronized
    private fun share(location: SmbLocation, server: SmbServer?): DiskShare {
        val key = key(location)
        shares[key]?.takeIf { it.isConnected }?.let { return it }
        return connect(location, server).also { shares[key] = it }
    }

    @Synchronized
    private fun evict(location: SmbLocation, broken: DiskShare?) {
        // Another thread may already have reconnected; leave its share alone.
        if (broken == null || shares[key(location)] !== broken) return
        shares.remove(key(location))
        runCatching { broken.close() }
    }

    private fun connect(location: SmbLocation, server: SmbServer?): DiskShare {
        val connection = client.connect(location.host, location.port)
        val auth = when {
            server == null || server.username.isBlank() -> AuthenticationContext.guest()
            else -> AuthenticationContext(server.username, server.password.toCharArray(), server.domain.ifBlank { null })
        }
        val session = connection.authenticate(auth)
        return session.connectShare(location.share) as? DiskShare
            ?: error("${location.share} is not a file share")
    }

    private fun key(location: SmbLocation) = "${location.host.lowercase()}:${location.port}/${location.share.lowercase()}"

    companion object {
        /** Large reads keep 4K remuxes (80–120 Mbps) fed over SMB. */
        const val READ_SIZE = 4 * 1024 * 1024

        private val fileStatuses = setOf(
            "STATUS_OBJECT_NAME_NOT_FOUND", "STATUS_OBJECT_PATH_NOT_FOUND", "STATUS_OBJECT_NAME_INVALID", "STATUS_NO_SUCH_FILE",
            "STATUS_ACCESS_DENIED", "STATUS_SHARING_VIOLATION", "STATUS_DELETE_PENDING", "STATUS_NOT_A_DIRECTORY", "STATUS_FILE_IS_A_DIRECTORY",
        )

        /** Whether an SMB error status is about one file or folder rather than the connection. */
        fun isAboutTheFile(status: String): Boolean = status in fileStatuses
    }
}
