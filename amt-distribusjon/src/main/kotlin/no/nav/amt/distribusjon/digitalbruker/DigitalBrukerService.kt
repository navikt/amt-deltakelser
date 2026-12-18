package no.nav.amt.distribusjon.digitalbruker

import no.nav.amt.distribusjon.distribusjonskanal.Distribusjonskanal
import no.nav.amt.distribusjon.distribusjonskanal.DokdistkanalClient
import no.nav.amt.distribusjon.distribusjonskanal.skalDistribueresDigitalt
import no.nav.amt.distribusjon.veilarboppfolging.VeilarboppfolgingClient

class DigitalBrukerService(
    private val dokdistkanalClient: DokdistkanalClient,
    private val veilarboppfolgingClient: VeilarboppfolgingClient,
) {
    companion object {
        fun skalDistribueresDigitalt(
            distribusjonskanal: Distribusjonskanal,
            erUnderManuellOppfolging: Boolean,
        ): Boolean = !erUnderManuellOppfolging && distribusjonskanal.skalDistribueresDigitalt()
    }

    suspend fun erDigital(personident: String): Boolean {
        val erUnderManuellOppfolging = veilarboppfolgingClient.erUnderManuellOppfolging(
            personident = personident,
            fresh = true,
        )
        if (erUnderManuellOppfolging) {
            return false
        }
        val distribusjonskanal = dokdistkanalClient.bestemDistribusjonskanal(
            personident = personident,
            fresh = true,
        )
        return distribusjonskanal.skalDistribueresDigitalt()
    }
}
