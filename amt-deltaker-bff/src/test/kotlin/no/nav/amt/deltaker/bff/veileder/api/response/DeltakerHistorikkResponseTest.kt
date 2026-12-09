package no.nav.amt.deltaker.bff.veileder.api.response

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.amt.deltaker.bff.commonresponse.PrisinformasjonResponse
import no.nav.amt.deltaker.bff.utils.TestData.lagEnkeltplassHistorikkMedVedtak
import no.nav.amt.deltaker.bff.utils.TestData.lagNavAnsatteForHistorikk
import no.nav.amt.deltaker.bff.utils.TestData.lagNavEnheterForHistorikk
import no.nav.amt.lib.models.deltakerliste.GjennomforingPameldingType
import no.nav.amt.lib.models.deltakerliste.Oppstartstype
import no.nav.amt.lib.utils.objectMapper
import no.nav.amt.lib.utils.writePolymorphicCollectionAsString
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.readValue

class DeltakerHistorikkResponseTest {
    private val historikk = lagEnkeltplassHistorikkMedVedtak()
    private val ansatte = lagNavAnsatteForHistorikk(historikk).associateBy { it.id }
    private val enheter = lagNavEnheterForHistorikk(historikk).associateBy { it.id }

    @Test
    fun `prisgodkjenning mappes som deltakerendring med nøstet variant`() {
        // Arrange

        // Act
        val response = tilResponse()
        val endringer = response.filterIsInstance<DeltakerEndringResponse>()
        val godkjentEndringsvedtak = endringer
            .single { it.endring is DeltakerEndringEndringResponse.GodkjennPrisinfoEndringsvedtak }
            .endring
            .shouldBeInstanceOf<DeltakerEndringEndringResponse.GodkjennPrisinfoEndringsvedtak>()
        val godkjentHovedvedtak = endringer
            .single { it.endring is DeltakerEndringEndringResponse.GodkjennPrisinfoHovedvedtak }
            .endring
            .shouldBeInstanceOf<DeltakerEndringEndringResponse.GodkjennPrisinfoHovedvedtak>()

        // Assert
        response.size shouldBe 2
        godkjentEndringsvedtak.prisinformasjon shouldBe PrisinformasjonResponse.Anskaffelse(35000, null)
        godkjentHovedvedtak.prisinformasjon shouldBe PrisinformasjonResponse.Anskaffelse(20000, null)
        godkjentHovedvedtak.vedtak.startdato.toString() shouldBe "2026-11-01"
        godkjentHovedvedtak.vedtak.bakgrunnsinformasjon shouldBe "Bakgrunn ved vedtak"
    }

    @Test
    fun `nøstet og separat vedtak bruker samme respons`() {
        // Arrange
        val historikkMedSeparatVedtak = tilResponse(
            pameldingstype = GjennomforingPameldingType.DIREKTE_VEDTAK,
        )

        // Act
        val separatVedtak = historikkMedSeparatVedtak.filterIsInstance<VedtakResponse>().single()
        val hovedvedtak = historikkMedSeparatVedtak
            .filterIsInstance<DeltakerEndringResponse>()
            .single { it.endring is DeltakerEndringEndringResponse.GodkjennPrisinfoHovedvedtak }
            .endring
            .shouldBeInstanceOf<DeltakerEndringEndringResponse.GodkjennPrisinfoHovedvedtak>()

        // Assert
        hovedvedtak.vedtak shouldBe separatVedtak
    }

    @Test
    fun `prisgodkjenning bevares gjennom JSON`() {
        // Arrange
        val response = tilResponse()
        val json = objectMapper.writePolymorphicCollectionAsString(response)

        // Act
        val deserialisert = objectMapper.readValue<List<DeltakerHistorikkResponse>>(json)

        // Assert
        deserialisert shouldBe response
        json.contains("EnkeltplassOkonomiGodkjent") shouldBe false
    }

    private fun tilResponse(pameldingstype: GjennomforingPameldingType? = null) = DeltakerHistorikkResponse.fromModels(
        models = historikk,
        arrangornavn = "Historisk opplæringssted",
        oppstartstype = Oppstartstype.LOPENDE,
        pameldingstype = pameldingstype,
        enheter = enheter,
        ansatte = ansatte,
    )
}
