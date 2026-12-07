package fr.heinisch.birthdayadapter.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpFragmentTest {

    private val sampleHtml = """
        <html>
        <body>
        <h2>Wie oft werden Kontaktereignisse in den Kalender synchronisiert?</h2>
        <p class="full-only">Dies geschieht alle 5 Tage und wird von Android selbst zusammen mit anderen Synchronisierungen durchgeführt.</p>
        <p>Für eine manuelle und sofortige Synchronisation drücke im Hauptmenü auf Jetzt synchronisieren.</p>

        <div class="full-only">
        <h2>Die Synchronisierung funktioniert nicht!</h2>
        <p>Stelle sicher, dass die App bei Nichtnutzung nicht pausiert wird.</p>
        </div>

        <h2>Hilf bei der Übersetzung</h2>
        <p>Bitte gehe auf Weblate.</p>
        </body>
        </html>
    """.trimIndent()

    @Test
    fun testFilterHelpHtml_fullVersion_includesAllSections() {
        val filtered = filterHelpHtml(sampleHtml, isFullVersion = true)

        assertTrue(filtered.contains("Dies geschieht alle 5 Tage"))
        assertTrue(filtered.contains("Für eine manuelle und sofortige Synchronisation"))
        assertTrue(filtered.contains("Die Synchronisierung funktioniert nicht!"))
        assertFalse(filtered.contains("class=\"full-only\""))
        assertFalse(filtered.contains("<div class=\"full-only\">"))
        assertFalse(filtered.contains("</div>"))
    }

    @Test
    fun testFilterHelpHtml_freeVersion_hidesFullOnlySections() {
        val filtered = filterHelpHtml(sampleHtml, isFullVersion = false)

        assertFalse(filtered.contains("Dies geschieht alle 5 Tage"))
        assertTrue(filtered.contains("Für eine manuelle und sofortige Synchronisation"))
        assertFalse(filtered.contains("Die Synchronisierung funktioniert nicht!"))
        assertTrue(filtered.contains("Hilf bei der Übersetzung"))
    }
}
