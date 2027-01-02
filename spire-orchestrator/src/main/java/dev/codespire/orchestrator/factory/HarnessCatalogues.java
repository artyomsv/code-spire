package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.HarnessImageCommand;
import dev.codespire.contract.event.HarnessImageResult;
import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.orchestrator.llm.LlmModelPricer;
import dev.codespire.orchestrator.llm.catalog.LlmModelCatalog;
import dev.codespire.orchestrator.llm.catalog.ResolvedModel;
import dev.codespire.orchestrator.pipeline.KafkaSends;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jboss.logging.Logger;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Which models each harness can run, as its agent image declares them (M3.5 part M).
 *
 * <p>The orchestrator asks and remembers; it never reads an image itself. It has no container runtime,
 * and on Kubernetes it never will, so the run worker — which must reach every agent image or no run could
 * start — reads the label and reports. What comes back is cached in {@code harness_catalogue}, and every
 * screen reads the cache: no page waits on a runtime, and an unfinished runtime arm degrades to the last
 * answer rather than to none.
 */
@ApplicationScoped
public class HarnessCatalogues {

    private static final Logger LOG = Logger.getLogger(HarnessCatalogues.class);

    /** The rows of the cache; this class decides which of them count. */
    @Inject HarnessCatalogueStore store;
    @Inject FactoryConfig config;
    /** The images listed beside each harness's own one. */
    @Inject ToolchainImages toolchains = new ToolchainImages();
    /** The offer of a harness that takes its models from the catalog (HarnessPolicy.offersFromCatalog). */
    @Inject LlmModelCatalog models;
    /** Whether an API key can pay for an offered model: every type the harness reports is priced. */
    @Inject LlmModelPricer pricer;

    @Inject @Channel("harness-image-commands-out")
    Emitter<HarnessImageCommand> commands;

    /** What a screen shows for one harness. */
    public record Catalogue(String harness, String image, HarnessImageResult.Status status,
                            List<HarnessImageResult.Model> models, Instant observedAt, String pinnedImage,
                            Instant failedAt) {

        public Catalogue(String harness, String image, HarnessImageResult.Status status,
                         List<HarnessImageResult.Model> models, Instant observedAt, String pinnedImage) {
            this(harness, image, status, models, observedAt, pinnedImage, null);
        }

        /** The models to OFFER: the ones the vendor wants shown, in the vendor's own order. */
        public List<HarnessImageResult.Model> offered() {
            return models.stream().filter(HarnessImageResult.Model::visible)
                    .sorted(Comparator.comparingInt(HarnessImageResult.Model::priority)).toList();
        }

        /** Whether this harness can run the model, whether or not the vendor offers it. */
        public Optional<HarnessImageResult.Model> find(String slug) {
            return models.stream().filter(model -> model.slug().equals(slug)).findFirst();
        }
    }

    /** The refresh schedule, read so that turning it off also turns off the ask at startup. */
    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "spire.harness-catalogue-interval", defaultValue = "10m")
    String refreshEvery;

    Clock clock = Clock.systemUTC();

    void onStart(@Observes StartupEvent event) {
        // "off" means off: a schedule switched off that still asked once per boot would put a broker
        // send into every test class's startup, for an answer nothing in that test reads.
        refresh();
    }

    /**
     * Asks again, for every configured harness and every toolchain image listed for one.
     *
     * <p>On a schedule as well as at startup, because an image can be rebuilt under the same tag, and
     * because a worker that was down at startup would otherwise leave the cache empty until the next
     * orchestrator restart. The answer is cheap: a label read, and a pull only the first time.
     */
    // Delayed: the startup ask already covers boot, and a first tick at startup ran before the Kafka
    // emitter was connected, logging an injection ERROR on every start (dev stack, 2026-09-23).
    @Scheduled(every = "${spire.harness-catalogue-interval:10m}", delayed = "1m",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void refresh() {
        if ("off".equalsIgnoreCase(refreshEvery)) return;
        targets().keySet().forEach(target -> describe(target, clock.instant()));
    }

    @Scheduled(every = "15s", delayed = "15s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void retryDue() {
        if ("off".equalsIgnoreCase(refreshEvery)) return;
        targets().forEach((target, keys) -> {
            Instant now = clock.instant();
            if (store.claimRetry(keys, target.image(), now)) describe(target, now);
        });
    }

    // Describe carries no toolchain name. One answer covers every configured alias in record().
    private record Target(String harness, String image) { }

    private Map<Target, List<String>> targets() {
        Map<Target, List<String>> targets = new LinkedHashMap<>();
        images().forEach((name, image) -> targets.computeIfAbsent(
                new Target(name.harness(), image), ignored -> new ArrayList<>()).add(name.key()));
        return targets;
    }

    private void describe(Target target, Instant now) {
        try {
            send(new HarnessImageCommand.Describe(UUID.randomUUID().toString(), target.harness(), target.image(), now));
        } catch (RuntimeException undelivered) {
            LOG.warnf("could not ask for the model catalogue of %s (%s)", target.harness(),
                    undelivered.getClass().getSimpleName());
        }
    }

    void send(HarnessImageCommand.Describe command) {
        KafkaSends.sendAndAwait(commands, command.harness(), command, "describe the image for " + command.harness());
    }

    /** Every image a run may use: each configured harness's own, and the toolchain images listed for one of those. */
    Map<HarnessImage, String> images() {
        Map<HarnessImage, String> images = new LinkedHashMap<>();
        Map<String, String> own = config.configuredAgentImages();
        own.forEach((harness, image) -> images.put(new HarnessImage(harness, null), image));
        toolchains.all().forEach((name, image) -> { if (own.containsKey(name.harness())) images.put(name, image); });
        return images;
    }

    private String configured(HarnessImage image) {
        return images().get(image);
    }

    /**
     * Stores an answer — unless it describes an image the harness no longer runs.
     *
     * <p>A different tag of the same repository may carry a different CLI and a different list, so an
     * answer that arrives after the configuration moved on would describe models that will not run.
     *
     * <p>An answer names its harness and its image, not a toolchain, so it is kept for every name that image has.
     */
    public void record(HarnessImageResult.Described answer) {
        List<HarnessImage> described = images().entrySet().stream()
                .filter(image -> image.getKey().harness().equals(answer.harness()) && image.getValue().equals(answer.image()))
                .map(Map.Entry::getKey).toList();
        if (described.isEmpty()) {
            LOG.infof("ignoring a model catalogue for %s that describes an image it no longer runs", answer.harness());
            return;
        }
        for (HarnessImage image : described) store.keep(image, answer);
    }

    /** One model a build setup may choose, and whether an API key can pay for it (a seat always can). */
    public record Offer(HarnessImageResult.Model model, boolean keyPriced) { }

    /**
     * The models to offer from a read catalogue: the ones the harness runs (its image's list, or the model
     * catalog for a harness that has none) that the resolver knows and has enabled. {@code keyPriced} says
     * whether every token type the harness reports is priced, which an API-key setup needs and a seat does not.
     *
     * <p>Offering is narrower than admitting on purpose: {@link #admit} still answers for every model the image
     * runs, so a saved setup whose model left the offer is refused with its own reason, never changed.
     */
    public List<Offer> offers(Catalogue catalogue) {
        if (catalogue.status() != HarnessImageResult.Status.OK) return List.of();
        List<Offer> offers = new ArrayList<>();
        for (HarnessImageResult.Model model : catalogue.offered()) {
            if (knownAndEnabled(model.slug())) {
                offers.add(new Offer(model, pricer.unpricedTypes(model.slug(), catalogue.harness()).isEmpty()));
            }
        }
        return List.copyOf(offers);
    }

    private boolean knownAndEnabled(String slug) {
        try {
            return models.resolve(slug).map(ResolvedModel::enabled).orElse(false);
        } catch (LlmModelCatalog.CatalogueReadFailed unreadable) {
            throw new IllegalStateException("The model catalogue could not be read", unreadable);
        }
    }

    /**
     * Why this harness cannot run the model at this level, or empty when it can — or when nobody can
     * know, which lets a model through and refuses a level (design §6A.4a).
     *
     * <p>Asked at save, at preparation and at dispatch, because the image can change under a saved
     * setup between any two of them. Checking only the save let a setup saved against one image open
     * an approval, and start a build, against another that does not run it.
     */
    public Optional<String> refusal(String harness, String model, String effort) {
        return Optional.ofNullable(admit(harness, model, effort).refusal());
    }

    /** The same question about one image of the harness: {@link ToolchainImages#UNCONFIGURED} when it is not listed. */
    public Optional<String> refusal(HarnessImage image, String model, String effort) {
        return image.toolchain() == null ? refusal(image.harness(), model, effort)
                : Optional.ofNullable(admit(image, model, effort).refusal());
    }

    /**
     * What a build of this harness may run: a refusal, or the image to run it in.
     *
     * @param refusal why it may not run, or null
     * @param image   the image the checked list was read from, or the configured tag when nothing pinned one
     */
    public record Admission(String refusal, String image) { }

    /**
     * The check and the image from ONE read of the cache, so the list a build was checked against and
     * the image it runs in cannot come from two different answers.
     */
    public Admission admit(String harness, String model, String effort) {
        return read(new HarnessImage(harness, null)).admit(model, effort);
    }

    /** The same check for one image of the harness. A name the operator took off the list is refused, never replaced. */
    public Admission admit(HarnessImage image, String model, String effort) {
        if (image.toolchain() == null) return admit(image.harness(), model, effort);
        ImageRead read = read(image);
        return read.image() == null ? new Admission(ToolchainImages.UNCONFIGURED, null) : read.admit(model, effort);
    }

    /** One read of the cache: a list, and the image it was read from, or the configured tag when nothing pinned one. */
    private record ImageRead(Optional<Catalogue> catalogue, String image) {
        Admission admit(String model, String effort) {
            Optional<Catalogue> known = catalogue.filter(read -> read.status() == HarnessImageResult.Status.OK);
            if (known.isEmpty()) return new Admission(effort == null ? null : "effort_unverifiable", image);
            Optional<HarnessImageResult.Model> runs = known.get().find(model);
            if (runs.isEmpty()) return new Admission("model_not_run_by_harness", image);
            if (effort != null && !runs.get().efforts().contains(effort)) return new Admission("effort_not_offered", image);
            return new Admission(null, image);
        }
    }

    /** The one place that pairs a list with its image. An image that is not configured has neither. */
    private ImageRead read(HarnessImage image) {
        Optional<Catalogue> known = get(image);
        return new ImageRead(known, known.map(Catalogue::pinnedImage).orElseGet(() -> configured(image)));
    }

    /**
     * The image a run of this harness uses: the exact one the run worker last read, else the tag.
     *
     * <p>A tag can move, and two workers can hold different images under it; the pin cannot. Where
     * nothing has been read yet the tag is all there is, as before part M.
     */
    public String imageFor(String harness) {
        return read(new HarnessImage(harness, null)).image();
    }

    /**
     * The catalogue for a harness, or empty when nothing has been heard yet.
     *
     * <p>Empty is kept distinct from a catalogue whose status says why it has no models: "we have not
     * asked yet" and "the image declares nothing" send an operator to different places.
     */
    public Optional<Catalogue> get(String harness) {
        return get(new HarnessImage(harness, null));
    }

    /** The same for one image of the harness, which may run other models than the harness's own. */
    public Optional<Catalogue> get(HarnessImage image) {
        String harness = image.harness();
        String configured = configured(image);
        if (configured == null) return Optional.empty();
        // An answer for an image the configuration has since left is not served.
        Optional<Catalogue> stored = store.find(image).filter(known -> known.image().equals(configured));
        if (!HarnessPolicy.offersFromCatalog(harness)) return stored;
        return Optional.of(new Catalogue(harness, configured, HarnessImageResult.Status.OK,
                CatalogModelOffer.of(harness, models), stored.map(Catalogue::observedAt).orElse(null),
                stored.map(Catalogue::pinnedImage).orElse(null), stored.map(Catalogue::failedAt).orElse(null)));
    }
}
