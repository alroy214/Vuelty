package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NantesPreviewOptInTest {
    @get:Rule val compose = createComposeRule()

    @Test fun readsThreeFixedSourcesOnlyAfterTap() {
        val requested = CopyOnWriteArrayList<String>()
        val clock = Instant.parse("2026-12-12T02:00:00Z")
        val fixture = NantesPreviewRuntime(now = { clock }) { uri, _, _ ->
            requested += uri.toString()
            when (uri.toString()) {
                NantesCastleOrganizer.eventUrl -> event()
                NantesCastleOrganizer.hoursUrl -> hours()
                else -> listing()
            }
        }
        val scope = DayPreviewContext("disposable-trip", 7, LocalDate.of(2026, 12, 13), ZoneId.of("Europe/Paris"))
        compose.setContent { MaterialTheme { NantesPreviewCard(scope, "Nantes, France", fixture) } }
        compose.onNodeWithText(text(R.string.discovery_nantes_check)).assertExists()
        assertTrue(requested.isEmpty())
        compose.onNodeWithText(text(R.string.discovery_nantes_check)).performClick()
        compose.waitUntil(timeoutMillis = 12_000) {
            compose.onAllNodesWithText("Fixture castle event").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf(
            NantesDiscoveryFeed.request("3316523_19", scope.date).toString(),
            NantesCastleOrganizer.eventUrl,
            NantesCastleOrganizer.hoursUrl,
        ), requested.toList())
        assertTrue(requested.none { "disposable-trip" in it })
        compose.onNodeWithText(text(R.string.discovery_availability_unverified)).assertExists()
        compose.onNodeWithText(text(R.string.discovery_reservation_unknown)).assertExists()
    }

    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun listing() = """
        {"total_count":1,"results":[{"id_agenda_in":"3316523_19","date":"2026-12-13","ville":"Nantes",
        "lieu":"${NantesCastleOrganizer.listingVenue}","nom":"Fixture castle event",
        "heure_debut":"10:00","heure_fin":"18:00","annule":"non","complet":"non","reporte":"non","date_report":null}]}
    """.trimIndent()

    private fun event() = """
        <link rel="canonical" href="${NantesCastleOrganizer.eventUrl}" />
        <h1 >Grandir comme la rivière</h1>
        <h5 class="collapsible_title" data-id="1060462">Cet événement est programmé aux dates suivantes</h5>
        <div class="collapsible_content" id="cc_1060462">Dimanche 13 Décembre 2026<br/></div>
    """.trimIndent()

    private fun hours() = """
        <link rel="canonical" href="${NantesCastleOrganizer.hoursUrl}" />
        <h3 class="wp-block-heading" id="horaires">Horaires</h3>
        <p><strong>Intérieurs du château, musée, librairie-boutique et expositions</strong>
            <strong>temporaires</strong><br>10h à 18h, fermé le lundi</p>
        <p>Dernier accès billetterie 30 min avant la fermeture</p>
        <p>Fermetures annuelles du site 1<sup>er</sup> janvier, 1<sup>er</sup> mai, 1<sup>er</sup> novembre, 25 décembre</p>
        <h3 class="wp-block-heading" id="acces">Accès</h3>
    """.trimIndent()
}
