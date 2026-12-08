package no.nav.amt.deltaker.enkeltplass.kafka

import no.nav.amt.deltaker.Environment
import no.nav.amt.deltaker.enkeltplass.kafka.payload.gjennomforingrequest.GjennomforingRequestPayload
import no.nav.amt.lib.outbox.OutboxService

class GjennomforingRequestProducer(
    private val outboxService: OutboxService,
) {
    fun produce(payload: GjennomforingRequestPayload) {
        outboxService.insertRecord(
            topic = Environment.GJENNOMFORING_REQUEST_TOPIC,
            key = payload.gjennomforingId,
            value = payload,
        )
    }
}
