/* SPDX-License-Identifier: GPL-3.0-or-later */
package org.wizestream.plugin.internetarchive

import com.grack.nanojson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.plugin.TagBrowseRequest
import org.schabi.newpipe.extractor.plugin.TagCombination
import org.schabi.newpipe.extractor.plugin.TagContentRequest
import org.schabi.newpipe.extractor.plugin.TagQueryContext

class ArchiveTagCatalogTest {
    private val context = TagQueryContext(Localization.DEFAULT, ContentCountry.DEFAULT)

    @Test
    fun catalogPaginatesRealSubjectsAndRejectsChangedQuery() {
        val catalog = ArchiveTagCatalog(77) {
            JsonParser.`object`().from("""{"response":{"start":0,"numFound":3,"docs":[
                {"mediatype":"audio","subject":["Nature","Music","Nature"]},
                {"mediatype":"movies","subject":"Science"},
                {"mediatype":"audio","subject":"Restricted","access-restricted-item":true}
            ]}}""")
        }
        val request = TagBrowseRequest(context, "", emptyMap(), 2)
        val first = catalog.getTags(request, null)
        assertEquals(listOf("Music", "Nature"), first.entries.map { it.label })
        val cursor = requireNotNull(first.nextCursor)
        val second = catalog.getTags(request, cursor)
        assertEquals(listOf("Science"), second.entries.map { it.label })
        assertNull(second.nextCursor)
        assertThrows(ParsingException::class.java) {
            catalog.getTags(TagBrowseRequest(context, "Music", emptyMap(), 2), cursor)
        }
    }

    @Test
    fun tagContentRequiresActualSubjectMembership() {
        val catalog = ArchiveTagCatalog(77) {
            JsonParser.`object`().from("""{"response":{"start":0,"numFound":3,"docs":[
                {"identifier":"exact","title":"Exact","mediatype":"audio","subject":["Music","Nature"]},
                {"identifier":"partial","title":"Partial","mediatype":"audio","subject":"Music history"},
                {"identifier":"restricted","title":"Restricted","mediatype":"audio","subject":"Music","access-restricted-item":true}
            ]}}""")
        }
        val page = catalog.getTagContent(
            TagContentRequest(context, listOf("Music"), TagCombination.ALL, emptyList(), emptyMap(), 10), null
        )
        assertEquals(listOf("Exact"), page.items.map { it.name })
        assertEquals(listOf("Science", "Music"), ArchiveText.subjects(listOf("Science", "Music", "Science", "", 42)))
    }
}
