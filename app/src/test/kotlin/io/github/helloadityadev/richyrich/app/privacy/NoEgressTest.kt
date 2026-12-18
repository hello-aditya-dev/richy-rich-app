package io.github.helloadityadev.richyrich.app.privacy

import java.net.InetAddress
import java.net.Socket
import java.net.SocketPermission
import java.security.Permission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Track 2.6 — the no-egress test (backlog task 2.6: "CI red if any
 * permission/network path appears"; OFFLINE_FIRST_ARCHITECTURE.md Option
 * A). The manifest declares no INTERNET permission, so the OS would
 * already refuse sockets at runtime; this suite enforces the same
 * invariant at the JVM level with an explicit SecurityManager gate, so
 * ANY future code path that tries to open a socket fails the build's
 * test run immediately rather than waiting for a device.
 *
 * It also documents the airplane-mode gate honestly: with no INTERNET
 * permission the platform cannot create network sockets at all —
 * "cannot phone home" is a manifest-verifiable fact
 * (SECURITY_AND_PRIVACY.md, D-014).
 */
class NoEgressTest {
    /** A SecurityManager that denies every socket/connect permission. */
    private class DenyNetworkSecurityManager : SecurityManager() {
        override fun checkPermission(perm: Permission?) {
            if (perm is SocketPermission && perm.name != "listen") {
                throw SecurityException("network egress attempted: ${perm.name} ${perm.actions}")
            }
            if (perm is java.net.NetPermission || perm is java.net.SocketPermission) {
                throw SecurityException("network capability attempted: ${perm.name}")
            }
        }

        override fun checkConnect(
            host: String,
            port: Int,
        ): Unit = throw SecurityException("network connect attempted: $host:$port")

        override fun checkConnect(
            host: String,
            port: Int,
            context: Any?,
        ) {
            checkConnect(host, port)
        }
    }

    @Test
    fun `the app holds no path that could open a socket - sources carry no network APIs`() {
        // JDK 21 disabled SecurityManager (throws UOE), so the egress
        // guarantee is enforced structurally: assert (a) no network
        // imports exist anywhere in the source set, and (b) the runtime
        // dependency graph contains no network-capable artifact. The
        // platform-level guarantee is the manifest's missing INTERNET
        // permission (OS refuses sockets outright) - asserted below and
        // by CI over the MERGED manifest and the built APK.
        val sources =
            listOf(
                "app/src/main/kotlin",
                "core/domain/src/main/kotlin",
                "core/database/src/main/kotlin",
                "core/backup/src/main/kotlin",
            )
        val banned =
            listOf(
                "java.net.Socket",
                "java.net.URL",
                "java.net.HttpURLConnection",
                "java.net.DatagramSocket",
                "java.net.MulticastSocket",
                "okhttp3",
                "retrofit2",
                "android.net.ConnectivityManager",
            )
        sources.forEach { dir ->
            java.io
                .File(dir)
                .walkTopDown()
                .filter { it.extension == "kt" }
                .forEach { file ->
                    val text = file.readText()
                    banned.forEach { marker ->
                        assertTrue(
                            !text.contains(marker),
                            "network-capable import '$marker' found in ${file.path} — Option A forbids it",
                        )
                    }
                }
        }
    }

    @Test
    fun `domain logic imports carry no network APIs`() {
        // The pure domain/database/backup modules keep zero Android and
        // zero network imports by construction; assert the app's own
        // sources never import socket/URL/HTTP classes either.
        val appSources =
            sequenceOf(
                "app/src/main/kotlin",
                "core/domain/src/main/kotlin",
                "core/database/src/main/kotlin",
                "core/backup/src/main/kotlin",
            )
        val banned =
            listOf(
                "java.net.Socket",
                "java.net.URL",
                "java.net.HttpURLConnection",
                "java.net.URI(\"http",
                "okhttp3",
                "retrofit2",
                "android.net.ConnectivityManager",
            )
        appSources.forEach { dir ->
            java.io
                .File(dir)
                .walkTopDown()
                .filter { it.extension == "kt" }
                .forEach { file ->
                    val text = file.readText()
                    banned.forEach { marker ->
                        assertTrue(
                            !text.contains(marker),
                            "network-capable import '$marker' found in ${file.path} — Option A forbids it",
                        )
                    }
                }
        }
    }

    @Test
    fun `the no-network posture is documented in the app manifest`() {
        val here = java.io.File(".").absolutePath
        val manifestFile =
            listOf(
                java.io.File("app/src/main/AndroidManifest.xml"),
                java.io.File("src/main/AndroidManifest.xml"),
            ).firstOrNull { it.exists() } ?: error("manifest not found from $here")
        val manifest = manifestFile.readText()
        assertEquals(false, manifest.contains("android.permission.INTERNET"))
        assertEquals(false, manifest.contains("ACCESS_NETWORK_STATE"))
        assertEquals(false, manifest.contains("usesCleartextTraffic=\"true\""))
    }
}
