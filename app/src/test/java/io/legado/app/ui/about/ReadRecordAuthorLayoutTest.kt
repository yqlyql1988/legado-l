package io.legado.app.ui.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ReadRecordAuthorLayoutTest {

    @Test
    fun `read record row reserves an optional author line before reading time`() {
        val layout = File("app/src/main/res/layout/item_read_record.xml")
            .takeIf(File::isFile)
            ?: File("src/main/res/layout/item_read_record.xml")
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(layout)
        val textViews = document.getElementsByTagName("TextView")
        val byId = (0 until textViews.length).map { textViews.item(it) }
            .associateBy { it.attributes.getNamedItem("android:id").nodeValue }
        val authorRow = byId.getValue("@+id/tv_author").parentNode
        val rowId = authorRow.attributes.getNamedItem("android:id").nodeValue.replace("@+id/", "@id/")
        assertEquals("gone", authorRow.attributes.getNamedItem("android:visibility").nodeValue)
        for (id in listOf("@+id/tv_reading_time_tag", "@+id/tv_reading_time")) {
            assertEquals(rowId, byId.getValue(id).attributes.getNamedItem("app:layout_constraintTop_toBottomOf").nodeValue)
        }
    }

    @Test
    fun `read record last time follows the tallest reading time field`() {
        val layout = File("app/src/main/res/layout/item_read_record.xml")
            .takeIf(File::isFile)
            ?: File("src/main/res/layout/item_read_record.xml")
        val source = layout.readText()
        assertTrue(source.contains("android:id=\"@+id/reading_time_bottom\""))
        assertTrue(source.contains("app:constraint_referenced_ids=\"tv_reading_time_tag,tv_reading_time\""))
        assertTrue(source.contains("app:layout_constraintTop_toBottomOf=\"@id/reading_time_bottom\""))
    }
}
