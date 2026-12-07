/* SPDX-License-Identifier: GPL-3.0-or-later */
package org.wizestream.plugin.internetarchive

import com.grack.nanojson.JsonObject
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.kiosk.KioskExtractor
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandlerFactory
import org.schabi.newpipe.extractor.search.filter.FilterItem

/** Global, fixed public media scopes. No unsupported regional ranking is advertised. */
internal enum class ArchiveDiscovery(val kioskId: String, private val media: List<String>, private val sort: String) {
    RECENT("Recently Added", listOf("audio", "movies", "etree"), "addeddate"),
    POPULAR("Popular", listOf("audio", "movies", "etree"), "downloads"),
    MOVIES("Movies", listOf("movies"), "addeddate"),
    AUDIO("Audio", listOf("audio", "etree"), "addeddate"),
    LIVE_MUSIC("Live Music", listOf("etree"), "addeddate");

    fun pageUrl(page: Int): String = ArchiveSearch.catalogUrl("*:*", page, media, sort)

    fun pageNumber(page: Page): Int {
        val number = page.id?.toIntOrNull()
            ?: throw ParsingException("Archive discovery page has no valid position")
        if (number <= 1 || page.url != pageUrl(number) ||
            page.ids.orEmpty().size > MAX_SEEN_IDS ||
            page.ids.orEmpty().any { !ArchiveUrls.validIdentifier(it) }
        ) throw ParsingException("Archive discovery continuation changed its scope or position")
        return number
    }

    fun parse(json: JsonObject, page: Int, serviceId: Int, seen: Set<String>): InfoItemsPage<InfoItem> =
        ArchiveSearch.parseCatalog(json, page, serviceId, media.toSet(), seen) { next, ids ->
            Page(pageUrl(next), next.toString(), ids.takeLast(MAX_SEEN_IDS), null, null)
        }

    companion object {
        private const val MAX_SEEN_IDS = 2048
        fun byId(id: String): ArchiveDiscovery = entries.firstOrNull { it.kioskId == id }
            ?: throw ParsingException("Unknown Archive discovery kiosk")
    }
}

internal object ArchiveDiscoveryLinks : ListLinkHandlerFactory() {
    override fun getId(url: String): String = ArchiveDiscovery.entries.firstOrNull { it.pageUrl(1) == url }?.kioskId
        ?: throw ParsingException("Not an Archive discovery URL")

    override fun onAcceptUrl(url: String): Boolean = ArchiveDiscovery.entries.any { it.pageUrl(1) == url }

    override fun getUrl(id: String, contentFilter: List<FilterItem>?, sortFilter: List<FilterItem>?): String =
        ArchiveDiscovery.byId(id).pageUrl(1)
}

internal class ArchiveDiscoveryExtractor(
    service: StreamingService,
    handler: ListLinkHandler,
    kioskId: String
) : KioskExtractor<InfoItem>(service, handler, kioskId) {
    private val feed = ArchiveDiscovery.byId(kioskId)
    private lateinit var initial: InfoItemsPage<InfoItem>

    override fun getName(): String = feed.kioskId

    override fun onFetchPage(downloader: Downloader) {
        initial = feed.parse(ArchiveApi.get(feed.pageUrl(1), downloader, requireExactQuery = true), 1, serviceId, emptySet())
    }

    override fun getInitialPage(): InfoItemsPage<InfoItem> {
        assertPageFetched()
        return initial
    }

    override fun getPage(page: Page): InfoItemsPage<InfoItem> {
        val number = feed.pageNumber(page)
        return feed.parse(
            ArchiveApi.get(page.url, downloader, requireExactQuery = true),
            number,
            serviceId,
            page.ids.orEmpty().toSet()
        )
    }
}
