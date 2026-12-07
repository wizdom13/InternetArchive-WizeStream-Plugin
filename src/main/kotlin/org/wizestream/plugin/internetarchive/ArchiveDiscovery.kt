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
import org.schabi.newpipe.extractor.plugin.KioskBrowseRequest
import org.schabi.newpipe.extractor.plugin.KioskFilterGroup
import org.schabi.newpipe.extractor.plugin.KioskFilterKind
import org.schabi.newpipe.extractor.plugin.KioskFilterOption

/** Global, fixed public media scopes. No unsupported regional ranking is advertised. */
internal enum class ArchiveDiscovery(val kioskId: String, private val media: List<String>, private val sort: String) {
    RECENT("Recently Added", listOf("audio", "movies", "etree"), "addeddate"),
    POPULAR("Popular", listOf("audio", "movies", "etree"), "downloads"),
    MOVIES("Movies", listOf("movies"), "addeddate"),
    AUDIO("Audio", listOf("audio", "etree"), "addeddate"),
    LIVE_MUSIC("Live Music", listOf("etree"), "addeddate");

    fun defaultScope() = ArchiveDiscoveryScope(media, sort)
    fun pageUrl(page: Int): String = defaultScope().pageUrl(page)
    fun pageNumber(page: Page): Int = defaultScope().pageNumber(page)
    fun parse(json: JsonObject, page: Int, serviceId: Int, seen: Set<String>): InfoItemsPage<InfoItem> =
        defaultScope().parse(json, page, serviceId, seen)

    private fun options(): List<KioskFilterGroup> = buildList {
        add(KioskFilterGroup("sort", "Sort", KioskFilterKind.SORT, 1, false,
            listOf(KioskFilterOption("addeddate", "Recently added"), KioskFilterOption("downloads", "Most downloaded"))))
        if (media.size > 1) {
            val labels = mapOf("audio" to "Audio", "movies" to "Movies", "etree" to "Live music")
            add(KioskFilterGroup("media", "Media type", KioskFilterKind.CATEGORY, 1, false,
                media.map { KioskFilterOption(it, labels.getValue(it)) }))
        }
    }

    fun groups(request: KioskBrowseRequest): List<KioskFilterGroup> {
        scope(request)
        return options()
    }

    fun scope(request: KioskBrowseRequest): ArchiveDiscoveryScope {
        require(request.kioskId == kioskId)
        val groups = options().associateBy { it.id }
        require(request.selections.all { (key, values) ->
            val group = groups[key]
            group != null && values.size <= group.maxSelections && values.all { value -> group.options.any { it.id == value } }
        })
        return ArchiveDiscoveryScope(
            request.selections["media"]?.singleOrNull()?.let { listOf(it) } ?: media,
            request.selections["sort"]?.singleOrNull() ?: sort
        )
    }

    companion object {
        fun byId(id: String): ArchiveDiscovery = entries.firstOrNull { it.kioskId == id }
            ?: throw ParsingException("Unknown Archive discovery kiosk")
    }
}

/** Provider selections narrow the media scope and keep the existing public-access query. */
internal class ArchiveDiscoveryScope(private val media: List<String>, private val sort: String) {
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
    private val scope: ArchiveDiscoveryScope? = null
) : KioskExtractor<InfoItem>(service, handler, kioskId) {
    private val feed = ArchiveDiscovery.byId(kioskId)
    private val listing = scope ?: feed.defaultScope()
    private lateinit var initial: InfoItemsPage<InfoItem>

    override fun getName(): String = feed.kioskId

    override fun onFetchPage(downloader: Downloader) {
        initial = listing.parse(ArchiveApi.get(listing.pageUrl(1), downloader, requireExactQuery = true), 1, serviceId, emptySet())
    }

    override fun getInitialPage(): InfoItemsPage<InfoItem> {
        assertPageFetched()
        return initial
    }

    override fun getPage(page: Page): InfoItemsPage<InfoItem> {
        val number = listing.pageNumber(page)
        return listing.parse(
            ArchiveApi.get(page.url, downloader, requireExactQuery = true),
            number,
            serviceId,
            page.ids.orEmpty().toSet()
        )
    }
}
