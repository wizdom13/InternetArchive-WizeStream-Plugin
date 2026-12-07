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
internal enum class ArchiveDiscovery(val kioskId: String, val media: List<String>, val sort: String) {
    RECENT("Recently Added", listOf("audio", "movies", "etree"), "addeddate"),
    POPULAR("Popular", listOf("audio", "movies", "etree"), "downloads"),
    MOVIES("Movies", listOf("movies"), "addeddate"),
    AUDIO("Audio", listOf("audio", "etree"), "addeddate"),
    LIVE_MUSIC("Live Music", listOf("etree"), "addeddate");

    private val defaultScope get() = ArchiveDiscoveryScope(media, sort)

    fun pageUrl(page: Int): String = defaultScope.pageUrl(page)
    fun pageNumber(page: Page): Int = defaultScope.pageNumber(page)
    fun parse(json: JsonObject, page: Int, serviceId: Int, seen: Set<String>): InfoItemsPage<InfoItem> =
        defaultScope.parse(json, page, serviceId, seen)

    companion object {
        fun byId(id: String): ArchiveDiscovery = entries.firstOrNull { it.kioskId == id }
            ?: throw ParsingException("Unknown Archive discovery kiosk")
    }
}

/** Immutable query scope shared by first page, restoration and continuation. */
internal class ArchiveDiscoveryScope(
    val media: List<String>,
    val sort: String,
    val text: String = "*:*"
) {
    fun pageUrl(page: Int): String = ArchiveSearch.catalogUrl(text, page, media, sort)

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
    kioskId: String,
    private val scope: ArchiveDiscoveryScope = ArchiveDiscovery.byId(kioskId).let { ArchiveDiscoveryScope(it.media, it.sort) }
) : KioskExtractor<InfoItem>(service, handler, kioskId) {
    private val feed = ArchiveDiscovery.byId(kioskId)
    private lateinit var initial: InfoItemsPage<InfoItem>

    override fun getName(): String = feed.kioskId

    override fun onFetchPage(downloader: Downloader) {
        initial = scope.parse(ArchiveApi.get(scope.pageUrl(1), downloader, requireExactQuery = true), 1, serviceId, emptySet())
    }

    override fun getInitialPage(): InfoItemsPage<InfoItem> {
        assertPageFetched()
        return initial
    }

    override fun getPage(page: Page): InfoItemsPage<InfoItem> {
        val number = scope.pageNumber(page)
        return scope.parse(
            ArchiveApi.get(page.url, downloader, requireExactQuery = true),
            number,
            serviceId,
            page.ids.orEmpty().toSet()
        )
    }
}
