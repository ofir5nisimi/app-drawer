package com.appdrawer

import com.appdrawer.data.AppJson
import com.appdrawer.data.AppVersion
import com.appdrawer.data.Catalog
import com.appdrawer.data.CatalogApp
import com.appdrawer.data.computeUpdates
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTest {
    private fun version(name: String, code: Long) = AppVersion(
        versionName = name, versionCode = code, tag = "t-$name", releaseId = code, assetId = code * 10,
        assetName = "a-$name.apk", size = 100,
    )

    private val game = CatalogApp("com.x.game", "Game", versions = listOf(version("1.0", 1), version("1.2", 3), version("1.1", 2)))
    private val tool = CatalogApp("com.x.tool", "Tool", versions = listOf(version("2.0", 20)))

    @Test fun latestIsHighestVersionCode() {
        assertEquals("1.2", game.latest?.versionName)
    }

    @Test fun jsonRoundTrips() {
        val catalog = Catalog(apps = listOf(game, tool))
        val decoded = AppJson.decodeFromString<Catalog>(AppJson.encodeToString(catalog))
        assertEquals(catalog, decoded)
    }

    @Test fun unknownFieldsAreIgnored() {
        val json = """{"schema":1,"future":true,"apps":[{"packageName":"a.b","name":"AB","extra":1,"versions":[]}]}"""
        assertEquals("AB", AppJson.decodeFromString<Catalog>(json).apps.single().name)
    }

    @Test fun updatesOnlyForInstalledAndOutdatedApps() {
        val catalog = Catalog(apps = listOf(game, tool))
        // game installed at code 2 (outdated), tool not installed
        val updates = computeUpdates(catalog, mapOf("com.x.game" to 2L))
        assertEquals(listOf("com.x.game"), updates.map { it.first.packageName })
        assertEquals(3L, updates.single().second.versionCode)
        // up to date -> no updates
        assertTrue(computeUpdates(catalog, mapOf("com.x.game" to 3L, "com.x.tool" to 20L)).isEmpty())
    }
}
