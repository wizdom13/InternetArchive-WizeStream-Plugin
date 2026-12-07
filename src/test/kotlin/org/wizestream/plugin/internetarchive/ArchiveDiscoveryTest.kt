/* SPDX-License-Identifier: GPL-3.0-or-later */
package org.wizestream.plugin.internetarchive

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonWriter
import java.net.URLDecoder
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.kiosk.KioskBrowseInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.plugin.KioskBrowseRequest

class ArchiveDiscoveryTest {
    private val service = InternetArchiveService(1_234_567)

    @Test
    fun defaultKioskReturnsItemPlaylistsAndPaginatesWithoutPerItemMetadataCalls() {
        val feed = ArchiveDiscovery.RECENT
        val nextResponse = ArchiveSearchTest.response(2, 52, 50)
        val nextDocs = (nextResponse["response"] as JsonObject)["docs"] as JsonArray
        (nextDocs[0] as JsonObject)["identifier"] = "item-0"
        val network = FixtureDownloader(mapOf(
            feed.pageUrl(1) to FixtureResponse(JsonWriter.string(ArchiveSearchTest.response(50, 52))),
            feed.pageUrl(2) to FixtureResponse(JsonWriter.string(nextResponse))
        ))
        NewPipe.init(network)
        assertEquals(ArchiveDiscovery.entries.map { it.kioskId }.toSet(), service.kioskList.availableKiosks)
        assertEquals(feed.kioskId, service.kioskList.defaultKioskId)
        val info = KioskBrowseInfo.getInfo(service, feed.pageUrl(1))
        assertTrue(info.errors.isEmpty())
        assertEquals(50, info.relatedItems.size)
        assertTrue(info.relatedItems.all { it is PlaylistInfoItem })
        assertEquals("https://archive.org/details/item-0", info.relatedItems.first().url)
        val next = requireNotNull(info.nextPage)
        assertEquals(50, next.ids.size)
        val more = KioskBrowseInfo.getMoreItems(service, feed.pageUrl(1), next)
        assertEquals(listOf("https://archive.org/details/item-51"), more.items.map { it.url })
        assertFalse(more.hasNextPage())
        assertEquals(listOf(feed.pageUrl(1), feed.pageUrl(2)), network.requests)
    }

    @Test
    fun scopesUseFixedSortsAndRejectUnrelatedContinuationsBeforeNetworking() {
        val recent = ArchiveDiscovery.RECENT
        val movies = ArchiveDiscovery.MOVIES
        fun decoded(feed: ArchiveDiscovery) = URLDecoder.decode(feed.pageUrl(1), "UTF-8")
        assertTrue(decoded(recent).contains("sort[]=addeddate desc"))
        assertTrue(decoded(ArchiveDiscovery.POPULAR).contains("sort[]=downloads desc"))
        assertTrue(decoded(movies).contains("mediatype:(movies)"))
        assertTrue(decoded(ArchiveDiscovery.LIVE_MUSIC).contains("mediatype:(etree)"))
        for (feed in ArchiveDiscovery.entries) assertTrue(decoded(feed).contains("AND NOT access-restricted-item:true"))
        val network = FixtureDownloader(emptyMap())
        NewPipe.init(network)
        for (page in listOf(
            Page(movies.pageUrl(2), "2"),
            Page(recent.pageUrl(2).replace("archive.org", "evil.invalid"), "2"),
            Page(recent.pageUrl(2), "3"),
            Page(recent.pageUrl(2), "2", List(2049) { "item-$it" }, null, null)
        )) {
            assertThrows(ParsingException::class.java) { KioskBrowseInfo.getMoreItems(service, recent.pageUrl(1), page) }
        }
        assertTrue(network.requests.isEmpty())
    }

    @Test
    fun filteredDiscoveryCombinesScopedMediaRankingAndLiteralSubjects() {
        val request = KioskBrowseRequest(ArchiveDiscovery.RECENT.kioskId, Localization.DEFAULT, ContentCountry.DEFAULT,
            mapOf("sort" to listOf("downloads"), "media" to listOf("movies"), "subject" to listOf("space & science")))
        val scope = ArchiveKioskFilters.scope(request)
        val decoded = URLDecoder.decode(scope.pageUrl(1), "UTF-8")
        assertTrue(decoded.contains("subject:\"space & science\""))
        assertTrue(decoded.contains("mediatype:(movies)"))
        assertTrue(decoded.contains("sort[]=downloads desc"))
        assertTrue(decoded.contains("AND NOT access-restricted-item:true"))
        assertEquals(setOf("sort", "media", "subject"), service.describeKiosk(request).map { it.id }.toSet())
        val network = FixtureDownloader(emptyMap())
        NewPipe.init(network)
        assertThrows(ParsingException::class.java) {
            service.createFilteredKiosk(request).getPage(Page(ArchiveDiscovery.RECENT.pageUrl(2), "2"))
        }
        val outside = KioskBrowseRequest(ArchiveDiscovery.MOVIES.kioskId, Localization.DEFAULT, ContentCountry.DEFAULT,
            mapOf("media" to listOf("audio")))
        assertThrows(ParsingException::class.java) { service.createFilteredKiosk(outside) }
        assertTrue(network.requests.isEmpty())
    }

    @Test
    fun subjectOptionsAreExtractedFromBoundedUnrestrictedMatchingMetadata() {
        val json = ArchiveSearchTest.response(3, 3)
        val docs = (json["response"] as JsonObject)["docs"] as JsonArray
        (docs[0] as JsonObject)["subject"] = "Science"
        (docs[1] as JsonObject)["subject"] = "Science restricted"
        (docs[1] as JsonObject)["access-restricted-item"] = true
        (docs[2] as JsonObject)["subject"] = "Science film"
        (docs[2] as JsonObject)["mediatype"] = "movies"
        val result = ArchiveKioskFilters.parseOptions(json, 1, "fixture", setOf("audio"), "science")
        assertEquals(listOf("Science"), result.options.map { it.id })
        assertNull(result.nextCursor)
    }

    @Test
    fun mediaScopeAndAccessRestrictionsAreEnforcedEvenIfTheApiReturnsWrongItems() {
        val response = ArchiveSearchTest.response(3, 3)
        val docs = (response["response"] as JsonObject)["docs"] as JsonArray
        (docs[0] as JsonObject)["mediatype"] = "movies"
        (docs[1] as JsonObject)["mediatype"] = "movies"
        (docs[1] as JsonObject)["access-restricted-item"] = true
        val result = ArchiveDiscovery.MOVIES.parse(response, 1, service.serviceId, emptySet())
        assertEquals(listOf("https://archive.org/details/item-0"), result.items.map { it.url })
    }
}
