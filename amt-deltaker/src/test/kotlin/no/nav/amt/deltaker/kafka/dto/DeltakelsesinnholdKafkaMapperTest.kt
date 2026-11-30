package no.nav.amt.deltaker.kafka.dto

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import no.nav.amt.deltaker.kafka.payload.DeltakelsesinnholdKafkaMapper
import no.nav.amt.deltaker.kafka.payload.DeltakerEksternV1Dto
import no.nav.amt.deltaker.kafka.payload.DeltakerV1Dto
import no.nav.amt.lib.models.deltaker.Deltakelsesinnhold
import no.nav.amt.lib.models.deltaker.Innhold
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class DeltakelsesinnholdKafkaMapperTest {
    private val valgt = Innhold("Valgt innhold", "valgt", true, "Beskrivelse som ikke skal erstatte standardteksten")
    private val annetValgt = Innhold("Annet valgt innhold", "annet-valgt", true, null)
    private val ikkeValgt = Innhold("Ikke valgt innhold", "ikke-valgt", false, null)
    private val fritekst = Innhold.createFritekstInnhold("Beskrivelse av fritekstinnhold")

    @Nested
    inner class BuildV1 {
        @Test
        fun `mapper bare valgte elementer og bevarer rekkefølge og duplikater`() {
            // Arrange
            val innhold = Deltakelsesinnhold("Ledetekst", listOf(annetValgt, ikkeValgt, valgt, annetValgt))

            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildV1(innhold)

            // Assert
            resultat shouldBe DeltakerV1Dto.DeltakelsesinnholdDto(
                ledetekst = "Ledetekst",
                innhold = listOf(
                    DeltakerV1Dto.InnholdDto(annetValgt.tekst, annetValgt.innholdskode),
                    DeltakerV1Dto.InnholdDto(valgt.tekst, valgt.innholdskode),
                    DeltakerV1Dto.InnholdDto(annetValgt.tekst, annetValgt.innholdskode),
                ),
            )
        }

        @Test
        fun `tom innholdsliste gir tom liste og beholder ledeteksten`() {
            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildV1(Deltakelsesinnhold("Ledetekst", emptyList()))

            // Assert
            resultat shouldBe DeltakerV1Dto.DeltakelsesinnholdDto("Ledetekst", emptyList())
        }

        @Test
        fun `ingen valgte elementer gir tom liste`() {
            // Arrange
            val innhold = Deltakelsesinnhold("Ledetekst", listOf(ikkeValgt, fritekst.copy(valgt = false, beskrivelse = null)))

            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildV1(innhold)

            // Assert
            resultat.innhold shouldBe emptyList()
        }

        @Test
        fun `fritekstinnhold bruker standardteksten og ikke beskrivelsen`() {
            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildV1(Deltakelsesinnhold("Ledetekst", listOf(fritekst)))

            // Assert
            resultat.innhold shouldBe listOf(DeltakerV1Dto.InnholdDto(fritekst.tekst, fritekst.innholdskode))
        }

        @Test
        fun `bevarer manglende ledetekst`() {
            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildV1(Deltakelsesinnhold(null, listOf(valgt)))

            // Assert
            resultat shouldBe DeltakerV1Dto.DeltakelsesinnholdDto(null, listOf(DeltakerV1Dto.InnholdDto(valgt.tekst, valgt.innholdskode)))
        }

        @Test
        fun `fritekst uten beskrivelse beholder standardteksten`() {
            // Arrange
            val innhold = Deltakelsesinnhold("Ledetekst", listOf(fritekst.copy(beskrivelse = null)))

            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildV1(innhold)

            // Assert
            resultat.innhold shouldBe listOf(DeltakerV1Dto.InnholdDto(fritekst.tekst, fritekst.innholdskode))
        }
    }

    @Nested
    inner class BuildEksternV1 {
        @Test
        fun `mapper bare valgte elementer og bevarer rekkefølge og duplikater`() {
            // Arrange
            val innhold = Deltakelsesinnhold("Ledetekst", listOf(annetValgt, ikkeValgt, valgt, annetValgt))

            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildEksternV1(innhold)

            // Assert
            resultat shouldBe DeltakerEksternV1Dto.DeltakelsesinnholdDto(
                ledetekst = "Ledetekst",
                valgtInnhold = listOf(
                    DeltakerEksternV1Dto.InnholdDto(annetValgt.tekst, annetValgt.innholdskode),
                    DeltakerEksternV1Dto.InnholdDto(valgt.tekst, valgt.innholdskode),
                    DeltakerEksternV1Dto.InnholdDto(annetValgt.tekst, annetValgt.innholdskode),
                ),
            )
        }

        @Test
        fun `tom innholdsliste gir tom liste og beholder ledeteksten`() {
            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildEksternV1(Deltakelsesinnhold("Ledetekst", emptyList()))

            // Assert
            resultat shouldBe DeltakerEksternV1Dto.DeltakelsesinnholdDto("Ledetekst", emptyList())
        }

        @Test
        fun `ingen valgte elementer gir tom liste`() {
            // Arrange
            val innhold = Deltakelsesinnhold("Ledetekst", listOf(ikkeValgt, fritekst.copy(valgt = false, beskrivelse = null)))

            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildEksternV1(innhold)

            // Assert
            resultat.valgtInnhold shouldBe emptyList()
        }

        @Test
        fun `fritekstinnhold bruker beskrivelsen og ikke standardteksten`() {
            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildEksternV1(Deltakelsesinnhold("Ledetekst", listOf(fritekst)))

            // Assert
            resultat.valgtInnhold shouldBe listOf(
                DeltakerEksternV1Dto.InnholdDto("Beskrivelse av fritekstinnhold", fritekst.innholdskode),
            )
        }

        @Test
        fun `bevarer manglende ledetekst`() {
            // Act
            val resultat = DeltakelsesinnholdKafkaMapper.buildEksternV1(Deltakelsesinnhold(null, listOf(valgt)))

            // Assert
            resultat shouldBe DeltakerEksternV1Dto.DeltakelsesinnholdDto(
                null,
                listOf(DeltakerEksternV1Dto.InnholdDto(valgt.tekst, valgt.innholdskode)),
            )
        }

        @Test
        fun `valgt fritekst uten beskrivelse kaster feil`() {
            // Arrange
            val innhold = Deltakelsesinnhold("Ledetekst", listOf(fritekst.copy(beskrivelse = null)))

            // Act / Assert
            shouldThrow<NullPointerException> {
                DeltakelsesinnholdKafkaMapper.buildEksternV1(innhold)
            }
        }
    }
}
