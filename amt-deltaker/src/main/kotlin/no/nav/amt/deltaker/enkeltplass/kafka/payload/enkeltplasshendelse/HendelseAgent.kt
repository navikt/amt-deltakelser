package no.nav.amt.deltaker.enkeltplass.kafka.payload.enkeltplasshendelse

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo

/** Ansatt eller system som har behandlet eller besluttet prisinformasjon i Mulighetsrommet. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes(
    JsonSubTypes.Type(value = HendelseAgent.NavAnsatt::class, name = "NAV_ANSATT"),
    JsonSubTypes.Type(value = HendelseAgent.System::class, name = "SYSTEM"),
)
sealed interface HendelseAgent {
    /**
     * Nav-ansatt som har utført handlingen.
     *
     * @param navIdent Den ansattes Nav-ident.
     */
    data class NavAnsatt(
        val navIdent: String,
    ) : HendelseAgent

    /**
     * System som har utført handlingen, eksempelvis Tiltaksadministrasjon ved Arena-migrering.
     *
     * @param system Systemnavnet fra Mulighetsrommet.
     */
    data class System(
        val system: String,
    ) : HendelseAgent
}
