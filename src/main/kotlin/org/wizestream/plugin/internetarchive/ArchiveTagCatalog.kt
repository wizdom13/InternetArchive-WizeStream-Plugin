/* SPDX-License-Identifier: GPL-3.0-or-later */
package org.wizestream.plugin.internetarchive

import com.grack.nanojson.JsonObject
import java.security.MessageDigest
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.plugin.TagBrowseRequest
import org.schabi.newpipe.extractor.plugin.TagCapabilities
import org.schabi.newpipe.extractor.plugin.TagCatalogEntry
import org.schabi.newpipe.extractor.plugin.TagCatalogProvider
import org.schabi.newpipe.extractor.plugin.TagCombination
import org.schabi.newpipe.extractor.plugin.TagContentPage
import org.schabi.newpipe.extractor.plugin.TagContentRequest
import org.schabi.newpipe.extractor.plugin.TagOptionsPage
import org.schabi.newpipe.extractor.plugin.TagOptionsRequest
import org.schabi.newpipe.extractor.plugin.TagPage
import org.schabi.newpipe.extractor.plugin.TagQueryContext

/** Subject metadata from a bounded public media catalog, not a global tag index. */
internal class ArchiveTagCatalog(
    private val serviceId: Int,
    private val fetch: (String) -> JsonObject = {
        ArchiveApi.get(it, NewPipe.getDownloader(), requireExactQuery = true)
    }
) : TagCatalogProvider {
    private val media = listOf("audio", "movies", "etree")

    override fun getTagCapabilities(context: TagQueryContext): TagCapabilities = TagCapabilities(
        true, true, emptyList(), emptyList(), setOf(TagCombination.ALL, TagCombination.ANY), false, false
    )

    override fun getTags(request: TagBrowseRequest, cursor: String?): TagPage {
        if (request.selections.isNotEmpty()) throw ParsingException("Unsupported Archive tag filter")
        val term = request.query.trim()
        val expression = if (term.isEmpty()) "*:*" else "subject:" + quote(term)
        fun url(page: Int) = ArchiveSearch.catalogUrl(expression, page, media, "addeddate", subjectsOnly = true)
        val scope = fingerprint(request.context.toString() + "|" + request.pageSize + "|" + url(1))
        val parts = cursor?.split(':')
        if (parts != null && (parts.size != 4 || parts[0] != scope)) {
            throw ParsingException("Stale Archive tag cursor")
        }
        val page = if (parts == null) 1 else parts[1].toIntOrNull() ?: 0
        val offset = if (parts == null) 0 else parts[2].toIntOrNull() ?: -1
        if (page !in 1..10 || offset !in 0..99 || offset % request.pageSize != 0) {
            throw ParsingException("Invalid Archive tag cursor")
        }
        val options = ArchiveKioskFilters.parseOptions(fetch(url(page)), page, scope, media.toSet(), term)
        val labels = options.options.map { TagCatalogEntry(it.id, it.label, null) }
        val digest = fingerprint(labels.joinToString("\u0000") { it.id })
        if (offset > 0 && (parts?.get(3) != digest || offset >= labels.size)) {
            throw ParsingException("Archive tag page has changed")
        }
        if (offset == 0 && parts != null && parts[3] != "-") throw ParsingException("Invalid Archive tag cursor")
        val items = labels.drop(offset).take(request.pageSize)
        val end = offset + items.size
        val next = when {
            end < labels.size -> "$scope:$page:$end:$digest"
            options.nextCursor != null -> "$scope:" + (page + 1) + ":0:-"
            else -> null
        }
        return TagPage(items, next)
    }

    override fun getTagContent(request: TagContentRequest, cursor: String?): TagContentPage {
        if (request.selections.isNotEmpty() || request.excludedTagIds.isNotEmpty() ||
            request.tagIds.isEmpty() || request.tagIds.size > 3 ||
            ArchiveText.subjects(request.tagIds) != request.tagIds
        ) throw ParsingException("Unsupported Archive subject selection")
        val separator = if (request.combination == TagCombination.ALL) " AND " else " OR "
        val expression = request.tagIds.joinToString(separator) { "subject:" + quote(it) }
        fun url(page: Int) = ArchiveSearch.catalogUrl(
            expression, page, media, "addeddate", rows = request.pageSize, includeSubjects = true
        )
        val scope = fingerprint(request.context.toString() + "|" + url(1))
        val parts = cursor?.split(':')
        if (parts != null && (parts.size != 2 || parts[0] != scope)) {
            throw ParsingException("Stale Archive content cursor")
        }
        val page = if (parts == null) 1 else parts[1].toIntOrNull() ?: 0
        if (page !in 1..ArchiveSearch.MAX_RESULTS / request.pageSize) throw ParsingException("Invalid Archive content page")
        val result = ArchiveSearch.parseCatalog(
            fetch(url(page)), page, serviceId, media.toSet(), emptySet(), rows = request.pageSize,
            accept = { doc ->
                val subjects = ArchiveText.subjects(doc["subject"])
                if (request.combination == TagCombination.ALL) request.tagIds.all { it in subjects }
                else request.tagIds.any { it in subjects }
            }
        ) { next, _ -> Page(url(next), next.toString()) }
        return TagContentPage(result.items, emptyList(), result.nextPage?.id?.let { "$scope:$it" })
    }

    override fun searchTagOptions(request: TagOptionsRequest, cursor: String?): TagOptionsPage =
        throw ParsingException("Archive does not provide additional tag facets")

    private fun quote(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun fingerprint(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
