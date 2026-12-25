package com.appdrawer

import com.appdrawer.data.ApkMeta
import com.appdrawer.data.AppJson
import com.appdrawer.data.AppVersion
import com.appdrawer.data.AssetRef
import com.appdrawer.data.Catalog
import com.appdrawer.data.CatalogApp
import com.appdrawer.data.GitHubApi
import com.appdrawer.data.RepoConfig
import com.appdrawer.data.RepoScanner
import com.appdrawer.data.combineSources
import com.appdrawer.data.computeUpdates
import com.appdrawer.data.pickApkAsset
import com.appdrawer.install.explainInstallError
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections

class DiscoveryTest {
    private fun asset(id: Long, name: String) = AssetRef(id, name, 1000)

    // ---- choosing the APK in a release ----------------------------------------------------

    @Test fun picksTheOnlyApk() {
        assertEquals("app.apk", pickApkAsset(listOf(asset(1, "notes.txt"), asset(2, "app.apk")))?.name)
    }

    @Test fun prefersReleaseOverDebugBuild() {
        val r = pickApkAsset(listOf(asset(1, "app-debug.apk"), asset(2, "app-release.apk"), asset(3, "app-release-unsigned.apk")))
        assertEquals("app-release.apk", r?.name)
    }

    @Test fun prefersAssetNamedInMetadata() {
        assertEquals("b.apk", pickApkAsset(listOf(asset(1, "a.apk"), asset(2, "b.apk")), preferredName = "b.apk")?.name)
    }

    @Test fun refusesToGuessBetweenAbiSplits() {
        assertNull(pickApkAsset(listOf(asset(1, "app-arm64-v8a.apk"), asset(2, "app-armeabi-v7a.apk"))))
        assertEquals("app-universal.apk", pickApkAsset(listOf(asset(1, "app-arm64-v8a.apk"), asset(2, "app-universal.apk")))?.name)
    }

    @Test fun noApkMeansNotAnApp() {
        assertNull(pickApkAsset(listOf(asset(1, "source.zip"))))
    }

    // ---- joining catalog + discovered -----------------------------------------------------

    private fun v(code: Long, repo: String = "") = AppVersion("1.$code", code, "t$code", code, code * 10, "a.apk", 1, repo = repo)

    @Test fun catalogDetailsWinAndVersionsAreUnited() {
        val catalog = Catalog(apps = listOf(CatalogApp("com.x", "My Name", category = "Tools", versions = listOf(v(1), v(2)))))
        val found = listOf(CatalogApp("com.x", "Label", description = "from repo", versions = listOf(v(2, "o/x"), v(3, "o/x")), repo = "o/x"))
        val app = combineSources(catalog, found).apps.single()
        assertEquals("My Name", app.name)
        assertEquals("Tools", app.category)
        assertEquals("from repo", app.description)
        assertEquals(listOf(3L, 2L, 1L), app.versions.map { it.versionCode })
        assertEquals("", app.versions.first { it.versionCode == 2L }.repo) // the uploaded copy is kept for duplicates
        assertEquals("o/x", app.latest?.repo)
        assertTrue(app.inCatalog)
    }

    @Test fun detailsOnlyCatalogEntryRenamesDiscoveredApp() {
        val catalog = Catalog(apps = listOf(CatalogApp("com.x", "Renamed", repo = "o/x")))
        val found = listOf(CatalogApp("com.x", "Label", versions = listOf(v(5, "o/x")), repo = "o/x"))
        val app = combineSources(catalog, found).apps.single()
        assertEquals("Renamed", app.name)
        assertEquals(5L, app.latest?.versionCode)
        assertFalse(app.inCatalog)
    }

    @Test fun hiddenAppsAreLeftOut() {
        val found = listOf(CatalogApp("com.a", "A", versions = listOf(v(1, "o/a"))), CatalogApp("com.b", "B", versions = listOf(v(1, "o/b"))))
        assertEquals(listOf("com.b"), combineSources(null, found, hidden = setOf("com.a")).apps.map { it.packageName })
    }

    @Test fun discoveredNewerVersionIsAnUpdate() {
        val found = listOf(CatalogApp("com.a", "A", versions = listOf(v(4, "o/a"), v(3, "o/a"))))
        val updates = computeUpdates(combineSources(null, found), mapOf("com.a" to 3L))
        assertEquals(4L, updates.single().second.versionCode)
    }

    @Test fun signatureMismatchIsExplained() {
        val msg = explainInstallError("INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package com.a signatures do not match newer version")
        assertTrue(msg, msg.contains("different key"))
        assertEquals("something else", explainInstallError("something else"))
    }

    // ---- scanning against a fake GitHub ---------------------------------------------------

    private lateinit var server: MockWebServer
    private val requests = Collections.synchronizedList(mutableListOf<RecordedRequest>())
    private val probed = Collections.synchronizedList(mutableListOf<String>())

    private val agalaMeta = ApkMeta("com.ofirnisimi.agala", 10001, "1.0.1", "עגלה", apk = "agala-1.0.1.apk", sha256 = "abc")

    private fun repo(name: String, fork: Boolean = false, archived: Boolean = false, desc: String? = null) =
        """{"full_name":"me/$name","description":${desc?.let { "\"$it\"" } ?: "null"},"fork":$fork,"archived":$archived}"""

    private fun release(id: Long, tag: String, vararg assets: Pair<Long, String>, draft: Boolean = false, pre: Boolean = false, body: String? = "notes $tag") =
        """{"id":$id,"tag_name":"$tag","name":"$tag","body":${body?.let { "\"$it\"" } ?: "null"},"published_at":"2026-12-0${id % 9}T00:00:00Z","draft":$draft,"prerelease":$pre,
           "assets":[${assets.joinToString(",") { (aid, n) -> """{"id":$aid,"name":"$n","size":1234}""" }}]}"""

    @Before fun startServer() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val p = request.path!!
                fun json(s: String) = MockResponse().setBody(s).setHeader("Content-Type", "application/json")
                return when {
                    p.startsWith("/user/repos") || p.startsWith("/users/me/repos") -> json(
                        "[" + listOf(
                            repo("agala", desc = "Shopping list"), repo("wordpal"), repo("forked", fork = true), repo("old", archived = true),
                            repo("app-drawer-catalog"), repo("chordsheet_studio"), repo("broken"),
                            """{"full_name":"someone-else/shared","description":null,"fork":false,"archived":false}""",
                        ).joinToString(",") + "]",
                    )
                    p.startsWith("/repos/me/agala/releases?") -> json(
                        "[" + listOf(
                            release(9, "v1.1.0", 90L to "agala-1.1.0.apk", draft = true),
                            release(8, "v1.0.2-beta", 80L to "agala-1.0.2.apk", pre = true),
                            release(2, "v1.0.1", 21L to "agala-1.0.1.apk", 22L to "app-drawer.json", 23L to "agala-debug.apk"),
                            release(1, "v1.0.0", 11L to "agala-1.0.0.apk"), // no metadata, not newest: skipped, never downloaded
                        ).joinToString(",") + "]",
                    )
                    p == "/repos/me/agala/releases/assets/22" -> json(AppJson.encodeToString(agalaMeta))
                    p.startsWith("/repos/me/wordpal/releases?") -> json(
                        "[" + release(4, "v1.1", 41L to "WordPals-1.1.apk", body = null) + "," + release(3, "v1.0", 31L to "WordPals-1.0.apk") + "]",
                    )
                    p.startsWith("/repos/me/chordsheet_studio/releases?") -> json("[]")
                    p.startsWith("/repos/me/broken/releases?") -> MockResponse().setResponseCode(500).setBody("{\"message\":\"boom\"}")
                    else -> MockResponse().setResponseCode(404).setBody("{\"message\":\"Not Found\"}")
                }
            }
        }
        server.start()
    }

    @After fun stopServer() = server.shutdown()

    private fun api(cfg: RepoConfig) = GitHubApi({ cfg }, apiBase = server.url("/").toString().trimEnd('/'))

    private val probe: suspend (String, AssetRef) -> ApkMeta = { repo, a ->
        probed += "$repo#${a.id}"
        if (repo == "me/wordpal") ApkMeta("app.wordpals", 11, "1.1", "WordPals") else ApkMeta.INVALID
    }

    private val cfg = RepoConfig(owner = "me", repo = "app-drawer-catalog", token = "catalog-token", scanToken = "scan-token")

    @Test fun findsAppsInReleasesAndSkipsWhatIsNotAnApp() = runBlocking {
        val cache = mutableMapOf<String, ApkMeta>()
        val r = RepoScanner(api(cfg), cache, probe).scan("me", excludeRepos = setOf("me/app-drawer-catalog"))

        assertEquals(listOf("app.wordpals", "com.ofirnisimi.agala"), r.apps.map { it.packageName }.sorted())
        val agala = r.apps.first { it.packageName == "com.ofirnisimi.agala" }
        assertEquals("עגלה", agala.name)
        assertEquals("Shopping list", agala.description)
        assertEquals("me/agala", agala.repo)
        val ver = agala.versions.single() // draft, prerelease and the un-described old release are not listed
        assertEquals(10001L, ver.versionCode)
        assertEquals("agala-1.0.1.apk", ver.assetName) // the asset named in app-drawer.json, not the debug one
        assertEquals(21L, ver.assetId)
        assertEquals("abc", ver.sha256)
        assertEquals("notes v1.0.1", ver.changelog)
        assertEquals("me/agala", ver.repo)

        val wp = r.apps.first { it.packageName == "app.wordpals" }
        assertEquals("1.1", wp.latest?.versionName)
        assertEquals("", wp.latest?.changelog)
        assertEquals(listOf("me/wordpal#41"), probed) // only the newest APK without metadata is downloaded

        assertEquals(1, r.errors.size)
        assertTrue(r.errors.single(), r.errors.single().startsWith("me/broken"))
        assertEquals(setOf("me/broken"), r.failedRepos)
        assertEquals(4, r.reposScanned) // agala, wordpal, chordsheet_studio, broken — not forks, archived, the catalog or other owners

        val paths = requests.map { it.path!! }
        assertFalse(paths.any { it.contains("forked") || it.contains("/old/") || it.contains("app-drawer-catalog") || it.contains("someone-else") })
        assertFalse(paths.any { it.contains("assets/11") || it.contains("assets/90") || it.contains("assets/80") })
        assertTrue(requests.all { it.getHeader("Authorization") == "Bearer scan-token" })
        Unit
    }

    @Test fun secondScanUsesTheCacheInsteadOfDownloading() = runBlocking {
        val cache = mutableMapOf<String, ApkMeta>()
        RepoScanner(api(cfg), cache, probe).scan("me", setOf("me/app-drawer-catalog"))
        requests.clear(); probed.clear()
        // The cache survives a restart as JSON.
        val restored = AppJson.decodeFromString<Map<String, ApkMeta>>(AppJson.encodeToString(cache.toMap())).toMutableMap()
        val r = RepoScanner(api(cfg), restored, probe).scan("me", setOf("me/app-drawer-catalog"))
        assertEquals(2, r.apps.size)
        assertTrue(probed.isEmpty())
        assertFalse(requests.any { it.path!!.contains("/assets/") })
        Unit
    }

    @Test fun invalidApkIsRememberedAndNotDownloadedAgain() = runBlocking {
        val cache = mutableMapOf("me/wordpal#41" to ApkMeta.INVALID)
        val r = RepoScanner(api(cfg), cache, probe).scan("me", setOf("me/app-drawer-catalog"))
        assertFalse(r.apps.any { it.repo == "me/wordpal" })
        assertTrue(probed.isEmpty())
        Unit
    }

    @Test fun withoutTokenOnlyPublicReposOfOwnerAreListed() = runBlocking {
        val noToken = cfg.copy(token = "", scanToken = "")
        RepoScanner(api(noToken), mutableMapOf(), probe).scan("me", emptySet())
        val list = requests.first().path!!
        assertTrue(list, list.startsWith("/users/me/repos"))
        assertNull(requests.first().getHeader("Authorization"))
        Unit
    }

    @Test fun scanTokenFallsBackToCatalogToken() = runBlocking {
        RepoScanner(api(cfg.copy(scanToken = "")), mutableMapOf(), probe).scan("me", emptySet())
        assertEquals("Bearer catalog-token", requests.first().getHeader("Authorization"))
        Unit
    }

    @Test fun downloadsOfDiscoveredAppsUseTheirOwnRepo() = runBlocking {
        val f = java.io.File.createTempFile("download", ".json")
        api(cfg).downloadAsset("me/agala", 22, f) { }
        assertEquals(agalaMeta, AppJson.decodeFromString<ApkMeta>(f.readText()))
        val req = requests.last()
        assertEquals("/repos/me/agala/releases/assets/22", req.path)
        assertEquals("Bearer scan-token", req.getHeader("Authorization"))
        f.delete()
        Unit
    }
}
