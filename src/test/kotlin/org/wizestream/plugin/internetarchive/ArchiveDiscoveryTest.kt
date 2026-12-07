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
import org.schabi.newpipe.extractor.plugin.KioskBrowseRequest
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.localization.ContentCountry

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
    fun nativeFiltersNarrowScopeAndBindContinuationToSelections() {
        fun request(kiosk: String, selections: Map<String, List<String>>) =
            KioskBrowseRequest(kiosk, Localization("en", "US"), ContentCountry("US"), selections)
        val recent = ArchiveDiscovery.RECENT
        val selected = request(recent.kioskId, mapOf("sort" to listOf("downloads"), "media" to listOf("movies")))
        val scope = recent.scope(selected)
        val query = URLDecoder.decode(scope.pageUrl(1), "UTF-8")
        assertTrue(query.contains("mediatype:(movies)"))
        assertTrue(query.contains("sort[]=downloads desc"))
        assertTrue(query.contains("AND NOT access-restricted-item:true"))
        assertEquals(listOf("sort", "media"), service.describeKiosk(selected).map { it.id })
        val network = FixtureDownloader(emptyMap())
        NewPipe.init(network)
        val extractor = service.createFilteredKiosk(selected)
        assertEquals(recent.kioskId, extractor.id)
        assertEquals(service.serviceId, extractor.serviceId)
        assertThrows(ParsingException::class.java) { extractor.getPage(Page(recent.pageUrl(2), "2")) }
        assertThrows(IllegalArgumentException::class.java) {
            service.createFilteredKiosk(request(ArchiveDiscovery.MOVIES.kioskId, mapOf("media" to listOf("audio"))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            service.createFilteredKiosk(request(recent.kioskId, mapOf("sort" to listOf("invalid"))))
        }
        assertTrue(network.requests.isEmpty())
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
