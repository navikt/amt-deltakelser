package no.nav.amt.deltaker

import io.getunleash.DefaultUnleash
import io.getunleash.util.UnleashConfig
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.serialization.jackson3.jackson
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopPreparing
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.log
import io.ktor.server.netty.EngineMain
import kotlinx.coroutines.runBlocking
import no.nav.amt.deltaker.Environment.Companion.HTTP_CONNECT_TIMEOUT_MILLIS
import no.nav.amt.deltaker.Environment.Companion.HTTP_REQUEST_TIMEOUT_MILLIS
import no.nav.amt.deltaker.Environment.Companion.HTTP_SOCKET_TIMEOUT_MILLIS
import no.nav.amt.deltaker.api.external.response.DeltakelserResponseMapper
import no.nav.amt.deltaker.api.response.DeltakerResponseBuilder
import no.nav.amt.deltaker.api.response.TiltakskoordinatorResponseBuilder
import no.nav.amt.deltaker.application.plugins.OpprettKladdRequestValidator
import no.nav.amt.deltaker.application.plugins.configureAuthentication
import no.nav.amt.deltaker.application.plugins.configureMonitoring
import no.nav.amt.deltaker.application.plugins.configureRequestValidation
import no.nav.amt.deltaker.application.plugins.configureRouting
import no.nav.amt.deltaker.application.plugins.configureSerialization
import no.nav.amt.deltaker.auth.TilgangskontrollService
import no.nav.amt.deltaker.clients.oppfolgingstilfelle.IsOppfolgingstilfelleClient
import no.nav.amt.deltaker.digitalbruker.DigitalBrukerService
import no.nav.amt.deltaker.enkeltplass.EnkeltplassGjennomforingService
import no.nav.amt.deltaker.enkeltplass.EnkeltplassGodkjenningService
import no.nav.amt.deltaker.enkeltplass.EnkeltplassHendelseService
import no.nav.amt.deltaker.enkeltplass.EnkeltplassService
import no.nav.amt.deltaker.enkeltplass.GjennomforingRequestProducerService
import no.nav.amt.deltaker.enkeltplass.kafka.EnkeltplassDeltakerConsumer
import no.nav.amt.deltaker.enkeltplass.kafka.EnkeltplassHendelseConsumer
import no.nav.amt.deltaker.enkeltplass.kafka.GjennomforingRequestProducer
import no.nav.amt.deltaker.innbygger.DistribuerEndringProducer
import no.nav.amt.deltaker.innbygger.NavBrukerConsumer
import no.nav.amt.deltaker.innbygger.NavBrukerRepository
import no.nav.amt.deltaker.innbygger.NavBrukerService
import no.nav.amt.deltaker.job.DeltakelsesmengdeUpdateJob
import no.nav.amt.deltaker.job.SlettUtdatertKladdJob
import no.nav.amt.deltaker.job.StatusUpdateJob
import no.nav.amt.deltaker.kafka.AmtGjennomforingProducer
import no.nav.amt.deltaker.kafka.DeltakerEksternV1Producer
import no.nav.amt.deltaker.kafka.DeltakerProducer
import no.nav.amt.deltaker.kafka.DeltakerProducerService
import no.nav.amt.deltaker.kafka.DeltakerV1Producer
import no.nav.amt.deltaker.kafka.GjennomforingConsumer
import no.nav.amt.deltaker.kafka.payload.DeltakerKafkaPayloadBuilder
import no.nav.amt.deltaker.navansatt.NavAnsattConsumer
import no.nav.amt.deltaker.navansatt.NavAnsattRepository
import no.nav.amt.deltaker.navansatt.NavAnsattService
import no.nav.amt.deltaker.navenhet.NavEnhetConsumer
import no.nav.amt.deltaker.navenhet.NavEnhetRepository
import no.nav.amt.deltaker.navenhet.NavEnhetService
import no.nav.amt.deltaker.navtiltakskoordinator.EndringFraTiltakskoordinatorRepository
import no.nav.amt.deltaker.navtiltakskoordinator.TiltakskoordinatorEndringService
import no.nav.amt.deltaker.navtiltakskoordinator.TiltakskoordinatorService
import no.nav.amt.deltaker.navtiltakskoordinator.ulestdeltakerhendelse.DeltakerEndringHendelseConsumer
import no.nav.amt.deltaker.navtiltakskoordinator.ulestdeltakerhendelse.UlestHendelseRepository
import no.nav.amt.deltaker.navtiltakskoordinator.ulestdeltakerhendelse.UlestHendelseService
import no.nav.amt.deltaker.repository.DeltakerRepository
import no.nav.amt.deltaker.repository.GjennomforingRepository
import no.nav.amt.deltaker.repository.ImportertFraArenaRepository
import no.nav.amt.deltaker.repository.TiltakskoordinatorViewRepository
import no.nav.amt.deltaker.repository.VedtakRepository
import no.nav.amt.deltaker.service.DeltakerEndringBeregner
import no.nav.amt.deltaker.service.DeltakerHistorikkService
import no.nav.amt.deltaker.service.DeltakerOppslagService
import no.nav.amt.deltaker.service.DeltakerService
import no.nav.amt.deltaker.service.DeltakerStatusLagringService
import no.nav.amt.deltaker.service.DeltakerStatusOppdateringService
import no.nav.amt.deltaker.service.DistribuerEndringService
import no.nav.amt.deltaker.service.HendelseFactory
import no.nav.amt.deltaker.service.VedtakService
import no.nav.amt.deltaker.service.VeilederEndringService
import no.nav.amt.deltaker.tiltak.TiltakConsumer
import no.nav.amt.deltaker.tiltak.TiltakRepository
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorConsumer
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorMeldingConsumer
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorMeldingProducer
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorRepository
import no.nav.amt.deltaker.tiltaksarrangor.ArrangorService
import no.nav.amt.deltaker.tiltaksarrangor.endring.EndringFraArrangorBehandletRepository
import no.nav.amt.deltaker.tiltaksarrangor.endring.EndringFraArrangorRepository
import no.nav.amt.deltaker.tiltaksarrangor.endring.EndringFraArrangorService
import no.nav.amt.deltaker.tiltaksarrangor.forslag.ForslagRepository
import no.nav.amt.deltaker.tiltaksarrangor.forslag.ForslagService
import no.nav.amt.deltaker.tiltaksarrangor.vurdering.VurderingRepository
import no.nav.amt.deltaker.tiltaksarrangor.vurdering.VurderingService
import no.nav.amt.deltaker.veileder.DeltakerLaaseService
import no.nav.amt.deltaker.veileder.InnsokRepository
import no.nav.amt.deltaker.veileder.InnsokService
import no.nav.amt.deltaker.veileder.KladdService
import no.nav.amt.deltaker.veileder.PameldingService
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringRepository
import no.nav.amt.deltaker.veileder.endring.DeltakerEndringService
import no.nav.amt.lib.kafka.Producer
import no.nav.amt.lib.kafka.config.KafkaConfigImpl
import no.nav.amt.lib.kafka.config.LocalKafkaConfig
import no.nav.amt.lib.ktor.auth.AzureAdTokenClient
import no.nav.amt.lib.ktor.clients.AmtPersonServiceClient
import no.nav.amt.lib.ktor.clients.arrangor.AmtArrangorClient
import no.nav.amt.lib.ktor.clients.distribusjon.AmtDistribusjonClient
import no.nav.amt.lib.ktor.clients.kodeverk.OpplaringKategoriseringClient
import no.nav.amt.lib.ktor.routing.isReadyKey
import no.nav.amt.lib.outbox.OutboxProcessor
import no.nav.amt.lib.outbox.OutboxService
import no.nav.amt.lib.utils.database.Database
import no.nav.amt.lib.utils.job.JobManager
import no.nav.amt.lib.utils.leaderelection.Leader
import no.nav.amt.lib.utils.leaderelection.LeaderElectionClient
import no.nav.amt.lib.utils.leaderelection.LeaderProvider
import no.nav.amt.lib.utils.unleash.CommonUnleashToggle
import no.nav.poao_tilgang.client.PoaoTilgangCachedClient
import no.nav.poao_tilgang.client.PoaoTilgangHttpClient

val env = Environment()

fun main(args: Array<String>) = EngineMain.main(args)

fun Application.module() {
    configureSerialization()

    val environment = env

    Database.init(environment.databaseConfig)

    val httpClient = HttpClient(CIO.create()) {
        install(ContentNegotiation) {
            jackson()
        }

        install(HttpTimeout) {
            requestTimeoutMillis = HTTP_REQUEST_TIMEOUT_MILLIS
            connectTimeoutMillis = HTTP_CONNECT_TIMEOUT_MILLIS
            socketTimeoutMillis = HTTP_SOCKET_TIMEOUT_MILLIS
        }
    }

    val leaderProvider = LeaderProvider { path ->
        val url = if (path.startsWith("http://")) path else "http://$path"
        httpClient.get(url).body<Leader>()
    }
    val leaderElection = LeaderElectionClient(leaderProvider, environment.electorPath)

    val azureAdTokenClient = AzureAdTokenClient(
        azureAdTokenUrl = environment.azureAdTokenUrl,
        clientId = environment.azureClientId,
        clientSecret = environment.azureClientSecret,
        httpClient = httpClient,
    )

    val amtPersonServiceClient = AmtPersonServiceClient(
        baseUrl = environment.amtPersonServiceUrl,
        scope = environment.amtPersonServiceScope,
        httpClient = httpClient,
        azureAdTokenClient = azureAdTokenClient,
    )

    val amtArrangorClient = AmtArrangorClient(
        baseUrl = environment.amtArrangorUrl,
        scope = environment.amtArrangorScope,
        httpClient = httpClient,
        azureAdTokenClient = azureAdTokenClient,
    )

    val isOppfolgingsTilfelleClient = IsOppfolgingstilfelleClient(
        baseUrl = environment.isOppfolgingstilfelleUrl,
        scope = environment.isOppfolgingstilfelleScope,
        azureAdTokenClient = azureAdTokenClient,
        httpClient = httpClient,
    )

    val amtDistribusjonClient = AmtDistribusjonClient(
        baseUrl = environment.amtDistribusjonServiceUrl,
        scope = environment.amtDistribusjonServiceScope,
        azureAdTokenClient = azureAdTokenClient,
        httpClient = httpClient,
    )

    val opplaringKategoriseringClient = OpplaringKategoriseringClient(
        baseUrl = environment.mulighetsrommetApiUrl,
        scope = environment.mulighetsrommetApiScope,
        azureAdTokenClient = azureAdTokenClient,
        httpClient = httpClient,
    )

    val kafkaProducer = Producer<String, String>(
        if (Environment.isLocal()) LocalKafkaConfig() else KafkaConfigImpl(),
    )

    // START outbox config
    val outboxService = OutboxService()
    val jobManager = JobManager(
        isLeader = leaderElection::isLeader,
        applicationIsReady = { attributes.getOrNull(isReadyKey) == true },
    )

    val outboxProcessor = OutboxProcessor(
        outboxService = outboxService,
        jobManager = jobManager,
        producer = kafkaProducer,
    )
    outboxProcessor.start()
    // END outbox config

    val arrangorRepository = ArrangorRepository()
    val navAnsattRepository = NavAnsattRepository()
    val navEnhetRepository = NavEnhetRepository()
    val navBrukerRepository = NavBrukerRepository()
    val tiltakRepository = TiltakRepository()
    val gjennomforingRepository = GjennomforingRepository()
    val deltakerRepository = DeltakerRepository()
    val deltakerEndringRepository = DeltakerEndringRepository()
    val vedtakRepository = VedtakRepository()
    val forslagRepository = ForslagRepository()
    val endringFraArrangorRepository = EndringFraArrangorRepository()
    val endringFraArrangorBehandletRepository = EndringFraArrangorBehandletRepository()
    val importertFraArenaRepository = ImportertFraArenaRepository()
    val vurderingRepository = VurderingRepository()

    val poaoTilgangCachedClient = PoaoTilgangCachedClient.createDefaultCacheClient(
        PoaoTilgangHttpClient(
            baseUrl = environment.poaoTilgangUrl,
            tokenProvider = { runBlocking { azureAdTokenClient.getMachineToMachineTokenWithoutType(environment.poaoTilgangScope) } },
        ),
    )

    val tilgangskontrollService = TilgangskontrollService(poaoTilgangCachedClient)

    val navEnhetService = NavEnhetService(
        repository = navEnhetRepository,
        amtPersonServiceClient = amtPersonServiceClient,
    )

    val navAnsattService = NavAnsattService(
        repository = navAnsattRepository,
        amtPersonServiceClient = amtPersonServiceClient,
        navEnhetService = navEnhetService,
    )

    val navBrukerService = NavBrukerService(
        repository = navBrukerRepository,
        personServiceClient = amtPersonServiceClient,
        enhetService = navEnhetService,
        ansattService = navAnsattService,
    )

    val vurderingService = VurderingService(vurderingRepository)
    val arrangorService = ArrangorService(
        arrangorRepository = arrangorRepository,
        amtArrangorClient = amtArrangorClient,
    )

    val innsokRepository = InnsokRepository()
    val innsokService = InnsokService(repository = innsokRepository)
    val endringFraTiltakskoordinatorRepository = EndringFraTiltakskoordinatorRepository()
    val ulestHendelseRepository = UlestHendelseRepository()
    val ulestHendelseService = UlestHendelseService(ulestHendelseRepository)

    val deltakerHistorikkService = DeltakerHistorikkService(
        deltakerEndringRepository = deltakerEndringRepository,
        vedtakRepository = vedtakRepository,
        forslagRepository = forslagRepository,
        endringFraArrangorRepository = endringFraArrangorRepository,
        importertFraArenaRepository = importertFraArenaRepository,
        innsokRepository = innsokRepository,
        endringFraTiltakskoordinatorRepository = endringFraTiltakskoordinatorRepository,
        vurderingRepository = vurderingRepository,
    )

    val unleash = DefaultUnleash(
        UnleashConfig
            .builder()
            .appName(environment.appName)
            .instanceId(environment.appName)
            .unleashAPI("${environment.unleashUrl}/api")
            .apiKey(environment.unleashApiToken)
            .build(),
    )
    val unleashToggle = CommonUnleashToggle(unleash)

    val hendelseProducer = DistribuerEndringProducer(outboxService)

    val distribuerEndringService = DistribuerEndringService(
        hendelseProducer = hendelseProducer,
        navAnsattRepository = navAnsattRepository,
        navAnsattService = navAnsattService,
        navEnhetRepository = navEnhetRepository,
        navEnhetService = navEnhetService,
        hendelseFactory = HendelseFactory(deltakerHistorikkService),
        vurderingService = vurderingService,
        unleashToggle = unleashToggle,
    )

    val deltakerKafkaPayloadBuilder = DeltakerKafkaPayloadBuilder(
        navAnsattRepository = navAnsattRepository,
        navEnhetRepository = navEnhetRepository,
        deltakerHistorikkService = deltakerHistorikkService,
        vurderingRepository = vurderingRepository,
    )

    val deltakerProducer = DeltakerProducer(
        outboxService = outboxService,
    )
    val deltakerV1Producer = DeltakerV1Producer(
        outboxService = outboxService,
    )

    val deltakerEksternV1Producer = DeltakerEksternV1Producer(
        outboxService = outboxService,
    )

    val gjennomforingRequestProducer = GjennomforingRequestProducer(
        outboxService = outboxService,
    )

    val amtGjennomforingProducer = AmtGjennomforingProducer(
        outboxService = outboxService,
    )

    val deltakerProducerService = DeltakerProducerService(
        deltakerKafkaPayloadBuilder = deltakerKafkaPayloadBuilder,
        deltakerProducer = deltakerProducer,
        deltakerV1Producer = deltakerV1Producer,
        deltakerEksternV1Producer = deltakerEksternV1Producer,
        unleashToggle = unleashToggle,
    )

    val vedtakService = VedtakService(vedtakRepository)

    val deltakerOppslagService = DeltakerOppslagService(
        deltakerRepository = deltakerRepository,
        arrangorService = arrangorService,
    )

    val deltakerStatusLagringService = DeltakerStatusLagringService()

    val deltakerStatusOppdateringService = DeltakerStatusOppdateringService(
        deltakerRepository = deltakerRepository,
        deltakerOppslagService = deltakerOppslagService,
        deltakerStatusLagringService = deltakerStatusLagringService,
        deltakerProducerService = deltakerProducerService,
        vedtakService = vedtakService,
        distribuerEndringService = distribuerEndringService,
    )

    val deltakerService = DeltakerService(
        deltakerRepository = deltakerRepository,
        deltakerEndringRepository = deltakerEndringRepository,
        deltakerProducerService = deltakerProducerService,
        vedtakRepository = vedtakRepository,
        distribuerEndringService = distribuerEndringService,
        endringFraArrangorRepository = endringFraArrangorRepository,
        deltakerOppslagService = deltakerOppslagService,
        deltakerStatusLagringService = deltakerStatusLagringService,
        importertFraArenaRepository = importertFraArenaRepository,
        endringFraTiltakskoordinatorRepository = endringFraTiltakskoordinatorRepository,
        forslagRepository = forslagRepository,
    )

    val forslagService = ForslagService(
        forslagRepository = forslagRepository,
        arrangorMeldingProducer = ArrangorMeldingProducer(outboxService),
        deltakerService = deltakerService,
        deltakerProducerService = deltakerProducerService,
        navAnsattService = navAnsattService,
        navEnhetService = navEnhetService,
    )

    val deltakerEndringService = DeltakerEndringService(
        deltakerEndringRepository = deltakerEndringRepository,
        navAnsattRepository = navAnsattRepository,
        navEnhetRepository = navEnhetRepository,
        distribuerEndringService = distribuerEndringService,
        forslagService = forslagService,
        deltakerHistorikkService = deltakerHistorikkService,
    )

    val deltakelserResponseMapper = DeltakelserResponseMapper(
        deltakerHistorikkService = deltakerHistorikkService,
    )

    val gjennomforingRequestProducerService = GjennomforingRequestProducerService(
        navAnsattRepository = navAnsattRepository,
        navEnhetRepository = navEnhetRepository,
        vedtakService = vedtakService,
        gjennomforingRequestProducer = gjennomforingRequestProducer,
        gjennomforingRepository = gjennomforingRepository,
        amtGjennomforingProducer = amtGjennomforingProducer,
    )

    val enkeltplassGjennomforingService = EnkeltplassGjennomforingService(
        gjennomforingRequestProducerService = gjennomforingRequestProducerService,
        deltakerService = deltakerService,
    )

    val veilederEndringService = VeilederEndringService(
        deltakerService = deltakerService,
        deltakerRepository = deltakerRepository,
        deltakerEndringService = deltakerEndringService,
        deltakerEndringBeregner = DeltakerEndringBeregner(
            deltakerEndringService = deltakerEndringService,
            deltakerHistorikkService = deltakerHistorikkService,
        ),
        navAnsattService = navAnsattService,
        unleashToggle = unleashToggle,
        enkeltplassGjennomforingService = enkeltplassGjennomforingService,
        opplaringKategoriseringClient = opplaringKategoriseringClient,
    )

    val endringFraArrangorService = EndringFraArrangorService(
        deltakerService = deltakerService,
        endringFraArrangorRepository = endringFraArrangorRepository,
        endringFraArrangorBehandletRepository = endringFraArrangorBehandletRepository,
        distribuerEndringService = distribuerEndringService,
        deltakerHistorikkService = deltakerHistorikkService,
    )

    val opprettKladdRequestValidator = OpprettKladdRequestValidator(
        gjennomforingRepository = gjennomforingRepository,
        brukerService = navBrukerService,
        personServiceClient = amtPersonServiceClient,
        isOppfolgingsTilfelleClient = isOppfolgingsTilfelleClient,
    )

    val kladdService = KladdService(
        deltakerRepository = deltakerRepository,
        deltakerService = deltakerService,
        navBrukerService = navBrukerService,
        gjennomforingRepository = gjennomforingRepository,
    )

    val enkeltplassService = EnkeltplassService(
        deltakerRepository = deltakerRepository,
        deltakerService = deltakerService,
        gjennomforingRepository = gjennomforingRepository,
        navBrukerService = navBrukerService,
        tiltakRepository = tiltakRepository,
        navEnhetService = navEnhetService,
        navAnsattService = navAnsattService,
        vedtakService = vedtakService,
        arrangorService = arrangorService,
        opplaringKategoriseringClient = opplaringKategoriseringClient,
        deltakerProducerService = deltakerProducerService,
        innsokService = innsokService,
        distribuerEndringService = distribuerEndringService,
        gjennomforingRequestProducerService = gjennomforingRequestProducerService,
    )

    val enkeltplassGodkjenningService = EnkeltplassGodkjenningService(
        deltakerService = deltakerService,
        vedtakService = vedtakService,
        distribuerEndringService = distribuerEndringService,
        navAnsattService = navAnsattService,
    )
    val enkeltplassHendelseService = EnkeltplassHendelseService(
        deltakerRepository = deltakerRepository,
        godkjenningService = enkeltplassGodkjenningService,
    )

    val pameldingService = PameldingService(
        deltakerService = deltakerService,
        navAnsattService = navAnsattService,
        navEnhetService = navEnhetService,
        vedtakService = vedtakService,
        distribuerEndringService = distribuerEndringService,
        innsokService = innsokService,
        gjennomforingRequestProducerService = gjennomforingRequestProducerService,
    )

    val deltakerLaaseService = DeltakerLaaseService(
        deltakerRepository = deltakerRepository,
    )

    val tiltakskoordinatorEndringService = TiltakskoordinatorEndringService(
        deltakerService = deltakerService,
        endringFraTiltakskoordinatorRepository = endringFraTiltakskoordinatorRepository,
        deltakerProducerService = deltakerProducerService,
        distribuerEndringService = distribuerEndringService,
        vedtakService = vedtakService,
    )

    val tiltakskoordinatorService = TiltakskoordinatorService(
        deltakerRepository = deltakerRepository,
        navAnsattService = navAnsattService,
        navEnhetService = navEnhetService,
        deltakerLaaseService = deltakerLaaseService,
        tiltakskoordinatorEndringService = tiltakskoordinatorEndringService,
    )

    val digitalBrukerService = DigitalBrukerService(
        amtDistribusjonClient = amtDistribusjonClient,
    )

    val deltakerResponseBuilder = DeltakerResponseBuilder(
        navAnsattService = navAnsattService,
        navEnhetService = navEnhetService,
        digitalBrukerService = digitalBrukerService,
        deltakerHistorikkService = deltakerHistorikkService,
        forslagRepository = forslagRepository,
        deltakerLaaseService = deltakerLaaseService,
        vurderingRepository = vurderingRepository,
        deltakerRepository = deltakerRepository,
    )

    val tiltakskoordinatorViewRepository = TiltakskoordinatorViewRepository()

    val tiltakskoordinatorResponseBuilder = TiltakskoordinatorResponseBuilder(
        viewRepository = tiltakskoordinatorViewRepository,
        gjennomforingRepository = gjennomforingRepository,
        digitalBrukerService = digitalBrukerService,
        deltakerLaaseService = deltakerLaaseService,
    )

    val consumers = listOf(
        ArrangorConsumer(arrangorRepository),
        NavAnsattConsumer(navAnsattRepository, navAnsattService),
        NavBrukerConsumer(navBrukerRepository, navEnhetService, deltakerService, kladdService),
        TiltakConsumer(tiltakRepository, gjennomforingRepository, amtGjennomforingProducer),
        GjennomforingConsumer(
            gjennomforingRepository = gjennomforingRepository,
            deltakerRepository = deltakerRepository,
            tiltakRepository = tiltakRepository,
            arrangorService = arrangorService,
            deltakerService = deltakerService,
            deltakerStatusOppdateringService = deltakerStatusOppdateringService,
            deltakerProducerService = deltakerProducerService,
            kladdService = kladdService,
            amtGjennomforingProducer = amtGjennomforingProducer,
            unleashToggle = unleashToggle,
        ),
        EnkeltplassDeltakerConsumer(
            deltakerRepository,
            deltakerService,
            gjennomforingRepository,
            navBrukerService,
            importertFraArenaRepository,
            unleashToggle,
            deltakerProducerService,
        ),
        EnkeltplassHendelseConsumer(enkeltplassHendelseService = enkeltplassHendelseService),
        ArrangorMeldingConsumer(
            endringFraArrangorService,
            forslagRepository,
            forslagService,
            deltakerRepository,
            vurderingRepository,
            deltakerProducerService,
        ),
        NavEnhetConsumer(navEnhetRepository),
        DeltakerEndringHendelseConsumer(ulestHendelseService, ulestHendelseRepository),
    )
    consumers.forEach { it.start() }

    configureAuthentication(environment)

    configureRequestValidation(
        opprettKladdRequestValidator = opprettKladdRequestValidator,
    )

    configureRouting(
        pameldingService = pameldingService,
        deltakerService = deltakerService,
        deltakerRepository = deltakerRepository,
        gjennomforingRepository = gjennomforingRepository,
        deltakerHistorikkService = deltakerHistorikkService,
        tilgangskontrollService = tilgangskontrollService,
        deltakelserResponseMapper = deltakelserResponseMapper,
        deltakerProducerService = deltakerProducerService,
        unleashToggle = unleashToggle,
        innsokRepository = innsokRepository,
        vurderingRepository = vurderingRepository,
        distribuerEndringService = distribuerEndringService,
        endringFraTiltakskoordinatorRepository = endringFraTiltakskoordinatorRepository,
        navEnhetService = navEnhetService,
        navAnsattService = navAnsattService,
        vedtakRepository = vedtakRepository,
        deltakerResponseBuilder = deltakerResponseBuilder,
        tiltakskoordinatorResponseBuilder = tiltakskoordinatorResponseBuilder,
        kladdService = kladdService,
        enkeltplassService = enkeltplassService,
        veilederEndringService = veilederEndringService,
        gjennomforingRequestProducer = gjennomforingRequestProducer,
        tiltakskoordinatorService = tiltakskoordinatorService,
        forslagService = forslagService,
        forslagRepository = forslagRepository,
        ulestHendelseRepository = ulestHendelseRepository,
        enkeltplassGjennomforingService = enkeltplassGjennomforingService,
    )
    configureMonitoring()

    val statusUpdateJob = StatusUpdateJob(
        leaderElection = leaderElection,
        attributes = attributes,
        deltakerStatusOppdateringService = deltakerStatusOppdateringService,
    )
    statusUpdateJob.startJob()

    val slettUtdatertKladdJob = SlettUtdatertKladdJob(
        leaderElection = leaderElection,
        attributes = attributes,
        deltakerRepository = deltakerRepository,
        kladdService = kladdService,
    )
    slettUtdatertKladdJob.startJob()

    val deltakelsesmengdeUpdateJob = DeltakelsesmengdeUpdateJob(
        leaderElection = leaderElection,
        attributes = attributes,
        deltakerEndringRepository = deltakerEndringRepository,
        deltakerEndringService = deltakerEndringService,
        deltakerService = deltakerService,
    )
    deltakelsesmengdeUpdateJob.startJob()

    attributes.put(isReadyKey, true)

    monitor.subscribe(ApplicationStopPreparing) {
        attributes.put(isReadyKey, false)
        log.info("Shutting down application (ApplicationStopPreparing)")
    }

    monitor.subscribe(ApplicationStopping) {
        runBlocking {
            log.info("Shutting down consumers")
            consumers.forEach {
                runCatching {
                    it.close()
                }.onFailure { throwable ->
                    log.error("Error shutting down consumer", throwable)
                }
            }
        }
    }

    monitor.subscribe(ApplicationStopped) {
        log.info("Shutting down database")
        Database.close()

        log.info("Shutting down producers")
        runCatching {
            kafkaProducer.close()
        }.onFailure { throwable ->
            log.error("Error shutting down producers", throwable)
        }
    }
}
