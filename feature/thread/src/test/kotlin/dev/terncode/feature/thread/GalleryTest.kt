// Cases from T3 Code apps/mobile/src/lib/filePreviewGallery.test.ts ("image preview groups") at 2fe9f932 (MIT, see NOTICE),
// for the pictures of one delivered message: T3's composer and context galleries have no counterpart here.
package dev.terncode.feature.thread

import dev.terncode.feature.thread.ui.Gallery
import dev.terncode.feature.thread.view.AttachmentMark
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GalleryTest {
    private fun picture(id: String) = AttachmentMark("uploaded-$id", "$id.png", image = true)

    private fun ids(g: Gallery) = g.pictures.map { it.id }

    @Test
    fun `keeps one entry per image, in the order of the message`() {
        val a = picture("a")
        val b = picture("b")
        for ((chosen, message) in listOf(a to listOf(a, b), b to listOf(a, b), a to listOf(a, b, a, b), a to listOf(b, a, a))) {
            val g = Gallery.of(chosen, message)
            assertEquals(2, g.pictures.size)
            assertEquals(message.map { it.id }.distinct(), ids(g))
            assertEquals(ids(g).indexOf(chosen.id), g.start)
        }
    }

    @Test
    fun `opens at the picture that was tapped`() {
        val all = listOf(picture("a"), picture("b"), picture("c"))
        assertEquals(2, Gallery.of(all[2], all).start)
        assertEquals("uploaded-c", Gallery.of(all[2], all).pictures[2].id)
    }

    @Test
    fun `files that are no pictures are not in it`() {
        val doc = AttachmentMark("doc", "notes.pdf", image = false)
        val g = Gallery.of(picture("b"), listOf(picture("a"), doc, picture("b")))
        assertEquals(listOf("uploaded-a", "uploaded-b"), ids(g))
        assertEquals(1, g.start)
    }

    @Test
    fun `a chosen picture that is not among the others goes first`() {
        val g = Gallery.of(picture("x"), listOf(picture("a"), picture("b")))
        assertEquals(listOf("uploaded-x", "uploaded-a", "uploaded-b"), ids(g))
        assertEquals(0, g.start)
    }

    @Test
    fun `a file that is no picture is shown alone`() {
        val doc = AttachmentMark("doc", "notes.pdf", image = false)
        val g = Gallery.of(doc, listOf(picture("a"), doc))
        assertEquals(listOf("doc"), ids(g))
        assertEquals(0, g.start)
    }
}
