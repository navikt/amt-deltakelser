package no.nav.tiltaksarrangor.melding.forslag

import io.kotest.assertions.assertSoftly
import io.kotest.matchers.shouldBe
import no.nav.amt.lib.models.arrangor.melding.ForslagFraTiltaksarrangor
import no.nav.amt.lib.utils.objectMapper
import no.nav.tiltaksarrangor.consumer.model.NavAnsatt
import no.nav.tiltaksarrangor.consumer.model.NavEnhet
import no.nav.tiltaksarrangor.melding.MELDING_TOPIC
import no.nav.tiltaksarrangor.repositories.NavAnsattRepository
import no.nav.tiltaksarrangor.repositories.NavEnhetRepository
import no.nav.tiltaksarrangor.repositories.model.AnsattDbo
import no.nav.tiltaksarrangor.repositories.model.ArrangorDbo
import no.nav.tiltaksarrangor.repositories.model.DeltakerDbo
import no.nav.tiltaksarrangor.repositories.model.DeltakerlisteDbo
import no.nav.tiltaksarrangor.testutils.DeltakerContext
import no.nav.tiltaksarrangor.testutils.getArrangor
import no.nav.tiltaksarrangor.testutils.getDeltaker
import no.nav.tiltaksarrangor.testutils.getDeltakerliste
import no.nav.tiltaksarrangor.testutils.getKoordinator
import no.nav.tiltaksarrangor.testutils.getNavAnsatt
import no.nav.tiltaksarrangor.testutils.getNavEnhet
import org.springframework.context.ApplicationContext
import org.springframework.jdbc.core.JdbcTemplate
import tools.jackson.module.kotlin.readValue
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import kotlin.reflect.KClass

class ForslagCtx(
    applicationContext: ApplicationContext,
    var forslag: ForslagFraTiltaksarrangor,
    arrangor: ArrangorDbo = getArrangor(),
    deltakerliste: DeltakerlisteDbo = getDeltakerliste(arrangorId = arrangor.id),
    koordinator: AnsattDbo = getKoordinator(
        id = forslag.opprettetAvArrangorAnsattId,
        arrangorId = arrangor.id,
        deltakerlisteId = deltakerliste.id,
    ),
    deltaker: DeltakerDbo = getDeltaker(forslag.deltakerId, deltakerlisteId = deltakerliste.id),
) : DeltakerContext(
        applicationContext,
        arrangor = arrangor,
        deltakerliste = deltakerliste,
        koordinator = koordinator,
        deltaker = deltaker,
    ) {
    var navAnsatt: NavAnsatt? = null

    var navEnhet: NavEnhet? = null

    private val navAnsattRepository = getOrCreateBean { template -> NavAnsattRepository(template) }
    private val forslagRepository = getOrCreateBean { template -> ForslagRepository(template, objectMapper) }
    private val navEnhetRepository = getOrCreateBean { template -> NavEnhetRepository(template) }

    init {
        opprettNavAnsattForForslag()
    }

    fun setForslagGodkjent() {
        val status = ForslagFraTiltaksarrangor.Status.Godkjent(
            ForslagFraTiltaksarrangor.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
            LocalDateTime.now(),
        )

        forslag = forslag.copy(status = status)
        opprettNavAnsattForForslag()
    }

    fun medInaktiveForslag() {
        leggTilForslagMedStatus(
            ForslagFraTiltaksarrangor.Status.Tilbakekalt(
                UUID.randomUUID(),
                LocalDateTime.now(),
            ),
        )
        leggTilForslagMedStatus(
            ForslagFraTiltaksarrangor.Status.Godkjent(
                ForslagFraTiltaksarrangor.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
                LocalDateTime.now(),
            ),
        )
        leggTilForslagMedStatus(
            ForslagFraTiltaksarrangor.Status.Avvist(
                ForslagFraTiltaksarrangor.NavAnsatt(UUID.randomUUID(), UUID.randomUUID()),
                LocalDateTime.now(),
                "Avvist!",
            ),
        )
    }

    fun leggTilForslagMedStatus(status: ForslagFraTiltaksarrangor.Status) {
        forslagRepository.upsert(
            forlengDeltakelseForslag(
                deltakerId = deltaker.id,
                opprettetAvArrangorAnsattId = koordinator.id,
                status = status,
            ),
        )
    }

    fun upsertForslag() = forslagRepository.upsert(forslag)

    private fun opprettNavAnsattForForslag() {
        val forslagNavAnsatt = when (val status = forslag.status) {
            is ForslagFraTiltaksarrangor.Status.Avvist -> status.avvistAv
            is ForslagFraTiltaksarrangor.Status.Godkjent -> status.godkjentAv
            is ForslagFraTiltaksarrangor.Status.Tilbakekalt -> null
            ForslagFraTiltaksarrangor.Status.VenterPaSvar -> null
            is ForslagFraTiltaksarrangor.Status.Erstattet -> null
        }

        if (forslagNavAnsatt != null) {
            navAnsatt = getNavAnsatt(id = forslagNavAnsatt.id)
            navEnhet = getNavEnhet(id = forslagNavAnsatt.enhetId)
            navAnsatt?.let { navAnsattRepository.upsert(it) }
            navEnhet?.let { navEnhetRepository.upsert(it) }
        } else {
            navAnsatt = null
            navEnhet = null
        }
    }
}

fun forlengDeltakelseForslag(
    deltakerId: UUID = UUID.randomUUID(),
    opprettetAvArrangorAnsattId: UUID = UUID.randomUUID(),
    sluttdato: LocalDate = LocalDate.now(),
    begrunnelse: String = "Fordi...",
    status: ForslagFraTiltaksarrangor.Status = ForslagFraTiltaksarrangor.Status.VenterPaSvar,
) = ForslagFraTiltaksarrangor(
    id = UUID.randomUUID(),
    deltakerId = deltakerId,
    opprettetAvArrangorAnsattId = opprettetAvArrangorAnsattId,
    opprettet = LocalDateTime.now(),
    begrunnelse = begrunnelse,
    endring = ForslagFraTiltaksarrangor.ForlengDeltakelse(sluttdato),
    status = status,
)

fun <T : ForslagFraTiltaksarrangor.Endring> assertProducedForslag(
    jdbcTemplate: JdbcTemplate,
    forslagId: UUID,
    endringstype: KClass<T>,
) {
    val producedForslag = getProducedForslag(jdbcTemplate, forslagId)

    assertSoftly(producedForslag) {
        id shouldBe forslagId
        endring::class shouldBe endringstype
    }
}

fun getProducedForslag(
    jdbcTemplate: JdbcTemplate,
    id: UUID,
): ForslagFraTiltaksarrangor = jdbcTemplate
    .query(
        "SELECT value FROM kafka_producer_record WHERE topic = ? ORDER BY id",
        { rs, _ -> objectMapper.readValue<ForslagFraTiltaksarrangor>(rs.getBytes("value").toString(Charsets.UTF_8)) },
        MELDING_TOPIC,
    ).lastOrNull { it.id == id }
    ?: error("Forslag med id $id ble ikke produsert")
