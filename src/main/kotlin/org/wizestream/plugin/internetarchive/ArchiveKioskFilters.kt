/* SPDX-License-Identifier: GPL-3.0-or-later */
package org.wizestream.plugin.internetarchive

import com.grack.nanojson.JsonObject
import java.security.MessageDigest
import java.util.Locale
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.plugin.KioskBrowseRequest
import org.schabi.newpipe.extractor.plugin.KioskFilterGroup
import org.schabi.newpipe.extractor.plugin.KioskFilterKind
import org.schabi.newpipe.extractor.plugin.KioskFilterOption
import org.schabi.newpipe.extractor.plugin.KioskFilterOptionsPage

/** Subject options come from bounded public catalog metadata, never invented tags. */
internal object ArchiveKioskFilters {
    private val mediaLabels = linkedMapOf("audio" to "Audio", "movies" to "Movies", "etree" to "Live music")
    private val rankings = linkedMapOf("addeddate" to "Recently added", "downloads" to "Most downloaded")
    private const val MAX_SUBJECTS = 3
    private const val MAX_OPTION_PAGES = 10

    fun groups(request: KioskBrowseRequest): List<KioskFilterGroup> {
        scope(request)
        val feed = ArchiveDiscovery.byId(request.kioskId)
        return buildList {
            add(group("sort", "Ranking", KioskFilterKind.SORT, rankings, 1))
            if (feed.media.size > 1) {
                add(group("media", "Media type", KioskFilterKind.CATEGORY, mediaLabels.filterKeys { it in feed.media }, feed.media.size))
            }
            add(KioskFilterGroup("subject", "Subjects", KioskFilterKind.TAG, MAX_SUBJECTS, true, emptyList()))
        }
    }

    fun scope(request: KioskBrowseRequest, includeSubjects: Boolean = true): ArchiveDiscoveryScope {
        val feed = ArchiveDiscovery.byId(request.kioskId)
        if (request.selections.keys.any { it !in setOf("sort", "media", "subject") }) {
            throw ParsingException("Unknown Archive discovery filter")
        }
        val sortValues = request.selections["sort"].orEmpty()
        if (sortValues.size > 1 || sortValues.any { it !in rankings }) throw ParsingException("Unknown Archive ranking")
        val media = request.selections["media"].orEmpty()
        if (media.any { it !in feed.media } || media.isNotEmpty() && feed.media.size == 1) {
            throw ParsingException("Media selection is outside this Archive kiosk")
        }
        val subjects = request.selections["subject"].orEmpty()
        if (subjects.size > MAX_SUBJECTS || subjects.any { !validSubject(it) }) throw ParsingException("Invalid Archive subject")
        val text = if (!includeSubjects || subjects.isEmpty()) "*:*" else subjects.joinToString(" AND ") { "subject:" + quoted(it) }
        return ArchiveDiscoveryScope(
            feed.media.filter { media.isEmpty() || it in media },
            sortValues.singleOrNull() ?: feed.sort,
            text
        )
    }

    fun options(request: KioskBrowseRequest, groupId: String, query: String, cursor: String?): KioskFilterOptionsPage {
        if (groupId != "subject" || query.length > 128 || query.any(Char::isISOControl)) throw ParsingException("Invalid Archive subject search")
        val scope = scope(request, includeSubjects = false)
        val term = query.trim()
        val text = if (term.isEmpty()) "*:*" else "subject:" + quoted(term)
        fun url(page: Int) = ArchiveSearch.catalogUrl(text, page, scope.media, scope.sort, subjectsOnly = true)
        val token = MessageDigest.getInstance("SHA-256").digest(
            (request.kioskId + "|" + request.localization + "|" + request.contentCountry + "|" + url(1)).toByteArray(Charsets.UTF_8)
        ).joinToString("") { "%02x".format(it) }
        val page = if (cursor == null) 1 else {
            val pieces = cursor.split(':')
            if (pieces.size != 2 || pieces[0] != token) throw ParsingException("Stale Archive subject cursor")
            pieces[1].toIntOrNull()?.takeIf { it in 2..MAX_OPTION_PAGES } ?: throw ParsingException("Invalid Archive subject cursor")
        }
        val json = ArchiveApi.get(url(page), NewPipe.getDownloader(), requireExactQuery = true)
        return parseOptions(json, page, token, scope.media.toSet(), term)
    }

    internal fun parseOptions(json: JsonObject, page: Int, token: String, media: Set<String>, query: String): KioskFilterOptionsPage {
        val response = json["response"] as? JsonObject ?: throw ParsingException("Archive subject response missing")
        val docs = response["docs"] as? List<*> ?: throw ParsingException("Archive subject list missing")
        val start = ArchiveText.number(response["start"])
        val total = ArchiveText.number(response["numFound"])
        if (page !in 1..MAX_OPTION_PAGES || start != ((page - 1) * ArchiveSearch.PAGE_SIZE).toLong() ||
            total < 0 || docs.size > ArchiveSearch.PAGE_SIZE) throw ParsingException("Invalid Archive subject page")
        val labels = linkedSetOf<String>()
        for (doc in docs.filterIsInstance<JsonObject>()) {
            if (ArchiveItem.restricted(doc) || ArchiveText.value(doc["mediatype"]) !in media) continue
            val values = when (val value = doc["subject"]) {
                is String -> listOf(value)
                is List<*> -> value.filterIsInstance<String>()
                else -> emptyList()
            }
            for (label in values) {
                if (validSubject(label) && label.contains(query, ignoreCase = true)) labels.add(label)
                if (labels.size >= 100) break
            }
            if (labels.size >= 100) break
        }
        val next = if (docs.size == ArchiveSearch.PAGE_SIZE && start + docs.size < total && page < MAX_OPTION_PAGES) "$token:${page + 1}" else null
        return KioskFilterOptionsPage(labels.sortedBy { it.lowercase(Locale.ROOT) }.map { KioskFilterOption(it, it) }, next)
    }

    private fun validSubject(value: String): Boolean =
        value.isNotBlank() && value.length <= 128 && value == value.trim() && value.none(Char::isISOControl)

    private fun quoted(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun group(id: String, label: String, kind: KioskFilterKind, options: Map<String, String>, max: Int) =
        KioskFilterGroup(id, label, kind, max, false, options.map { (key, value) -> KioskFilterOption(key, value) })
}
