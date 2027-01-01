package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.contract.llm.HarnessTokenReport;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.repository.RepositoryView;
import dev.codespire.orchestrator.security.OidcSubjects;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The repository's build setup: what a prepared task copies when nobody types it (M3.5 part B).
 *
 * <p>The item-scoped endpoints in {@code WorkPreparationResource} cannot serve this screen. They need an
 * existing work item and pass its artifact evidence first, and setup happens before the first ticket
 * exists. The land setup (M4) lives here too: it is the same kind of per-repository factory setting.
 */
@Path("/api/repositories/{repository}/factory")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON) @Consumes(MediaType.APPLICATION_JSON)
public class RepositoryBuildResource {
    private static final org.jboss.logging.Logger LOG = org.jboss.logging.Logger.getLogger(RepositoryBuildResource.class);
    @Inject BuildDefaults defaults;
    @Inject LandSettings landSettings;
    @Inject FactoryConfig config;
    @Inject RepositoryRegistry repositories;
    @Inject RepositoryAccounts accounts;
    @Inject ProviderClients clients;
    @Inject SecurityIdentity identity;

    /**
     * The harnesses this deployment can actually run, each with the token types it can report. A name
     * without an agent image refuses at dispatch; a model that cannot price one of those types refuses
     * there too, so the screen is told both rather than guessing at either.
     *
     * @param verifyMaxSeconds the longest verify time limit a save accepts: this deployment's wall clock (M4)
     * @param preparations the preparation values a save accepts (M4 slice 3)
     * @param subscriptionHarnesses the listed harnesses a subscription seat may pay for (harness reviews 3b)
     * @param buildHarnesses the listed harnesses that may build; the others only review (harness reviews 3b)
     * @param toolchains per build harness, the names of the toolchain images a setup may choose; never an image reference
     * @param toolchainModels the same names, each with the models ITS image runs: another image may hold another CLI
     * @param tools the tools a check command may have, in the order of the catalog
     * @param checkImages whether the images of checks with tools can be made now
     */
    public record Options(List<String> harnesses, Map<String, List<String>> reportedTypes,
                          Map<String, HarnessModels> models, long verifyMaxSeconds, List<String> preparations,
                          List<String> subscriptionHarnesses, List<String> buildHarnesses,
                          Map<String, List<String>> toolchains,
                          Map<String, Map<String, HarnessModels>> toolchainModels,
                          List<CheckTools.ToolOffer> tools, CheckTools.Readiness checkImages) {}

    /**
     * The models a harness can run, as its image declares them, and why there are none when there are none.
     *
     * @param status {@code UNKNOWN} when nothing has been heard from the run worker yet, otherwise the
     *     image's own answer. An empty list means four different things, and a screen that cannot tell them
     *     apart can only show an empty dropdown.
     * @param offered the models to show, in the vendor's order. The vendor's hidden ones are left out:
     *     they still run if named, but an operator choosing from a list should see what the vendor offers.
     */
    /**
     * @param offered   the models a setup may choose: run by the harness, known and enabled
     * @param keyPriced the slugs of {@code offered} an API key can pay for; a seat may choose any of them
     */
    public record HarnessModels(String status, List<dev.codespire.contract.event.HarnessImageResult.Model> offered,
                                List<String> keyPriced) {}

    @Inject HarnessCatalogues catalogues;
    @Inject CheckTools checkTools;
    @Inject ToolchainImages toolchains = new ToolchainImages();
    /** @param account the role whose account answered, so a reviewer-confirmed head is not read as factory push access */
    public record Head(String branch, String commit, String account) {}

    /** @param toolNames the short names of the tools that the checks have, by id ({@link CheckTools#names}) */
    public record Setup(@JsonUnwrapped BuildDefaults.Defaults defaults, Map<String, String> toolNames) {}

    private Setup withNames(BuildDefaults.Defaults setup) {
        return new Setup(setup, checkTools.names(setup.verifyTools().stream().flatMap(List::stream)));
    }

    @GET @Path("/build")
    public Setup get(@PathParam("repository") UUID repository) {
        repositories.get(repository).orElseThrow(NotFoundException::new);
        return withNames(defaults.get(repository));
    }

    @GET @Path("/build/options")
    public Options options() {
        List<String> harnesses = config.configuredAgentImages().keySet().stream().sorted().toList();
        return new Options(harnesses,
                harnesses.stream().collect(java.util.stream.Collectors.toMap(harness -> harness,
                        harness -> HarnessTokenReport.reportedBy(harness).stream().map(Enum::name).sorted().toList())),
                harnesses.stream().collect(java.util.stream.Collectors.toMap(harness -> harness, this::modelsOf)),
                config.wallClockSeconds(), List.of(BuildDefaults.COMPOSED, BuildDefaults.GENERATED),
                harnesses.stream().filter(HarnessPolicy::allowsSubscription).toList(),
                harnesses.stream().filter(HarnessPolicy::allowsBuilds).toList(),
                harnesses.stream().filter(HarnessPolicy::allowsBuilds)
                        .collect(java.util.stream.Collectors.toMap(harness -> harness, toolchains::namesFor)),
                harnesses.stream().filter(HarnessPolicy::allowsBuilds)
                        .collect(java.util.stream.Collectors.toMap(harness -> harness, this::toolchainModelsOf)),
                checkTools.offers(), checkTools.readiness());
    }

    private Map<String, HarnessModels> toolchainModelsOf(String harness) {
        return toolchains.namesFor(harness).stream().collect(java.util.stream.Collectors.toMap(name -> name,
                name -> modelsIn(catalogues.get(new HarnessImage(harness, name)))));
    }

    private HarnessModels modelsOf(String harness) {
        return modelsIn(catalogues.get(harness));
    }

    private HarnessModels modelsIn(Optional<HarnessCatalogues.Catalogue> known) {
        return known.map(this::offeredBy).orElse(new HarnessModels("UNKNOWN", List.of(), List.of()));
    }

    private HarnessModels offeredBy(HarnessCatalogues.Catalogue catalogue) {
        List<HarnessCatalogues.Offer> offers = catalogues.offers(catalogue);
        return new HarnessModels(catalogue.status().name(), offers.stream().map(HarnessCatalogues.Offer::model).toList(),
                offers.stream().filter(HarnessCatalogues.Offer::keyPriced).map(offer -> offer.model().slug()).toList());
    }

    @PUT @Path("/build")
    public Setup save(@PathParam("repository") UUID repository, BuildDefaults.Input input) {
        String actor = OidcSubjects.of(identity);
        if (actor.isBlank()) throw new ForbiddenException("A verified operator identity is required");
        try {
            return withNames(defaults.save(repository, input, actor));
        } catch (BuildDefaults.Refused refused) {
            throw refused(switch (refused.reason()) {
                case "repository_unknown" -> 404;
                case "build_defaults_changed" -> 409;
                default -> 400;
            }, refused.reason());
        }
    }

    /**
     * The current head of one branch, read through the repository's own account.
     *
     * <p>The FACTORY account first, then the REVIEWER, exactly as the item-scoped read resolves them
     * ({@code WorkPreparationResource.head}): reading a branch head needs no push right, and a
     * repository being set up may not have bound its factory account yet. The screen says which one
     * answered, so nobody reads a REVIEWER-confirmed head as proof that the factory can push.
     */
    @GET @Path("/branch-head")
    public Head head(@PathParam("repository") UUID repository, @QueryParam("branch") String branch) {
        if (branch == null || branch.isBlank()) throw new BadRequestException("A base branch is required");
        RepositoryView view = repositories.get(repository).orElseThrow(NotFoundException::new);
        var factory = accounts.resolve(repository, ProviderRole.FACTORY);
        var account = factory.or(() -> accounts.resolve(repository, ProviderRole.REVIEWER))
                .orElseThrow(() -> refused(409, "repository_account_missing"));
        ProviderRole role = factory.isPresent() ? ProviderRole.FACTORY : ProviderRole.REVIEWER;
        String name = branch.trim();
        // Built OUTSIDE the try, so a local client-construction fault stays a 500 rather than being
        // reported as a forge that did not confirm the branch. Only the forge call is caught below.
        var scm = clients.diffSource(account);
        try {
            return new Head(name, scm.fetchBranchHead(new RepoRef(view.workspace(), view.slug()), name), role.name());
        } catch (UnsupportedOperationException unsupported) {
            throw refused(501, "branch_head_unsupported");
        } catch (RuntimeException refusedByForge) {
            // Only the failure type is logged. Adapter messages carry request paths and response-body
            // snippets from the forge, and the branch is operator input, so neither goes to the log.
            LOG.warnf("repository %s: the forge did not confirm the requested branch (%s)",
                    repository, refusedByForge.getClass().getSimpleName());
            throw refused(502, "branch_head_unconfirmed");
        }
    }

    /** The land setup with its values in the lower-case words the table and the screen use. */
    public record Land(long revision, String mergeMethod, String ticketRule, int fixAttempts, String updatedBy, Instant updatedAt) {
        static Land of(LandSettings.Settings settings) {
            return new Land(settings.revision(), LandSettings.wire(settings.mergeMethod()), LandSettings.wire(settings.ticketRule()),
                    settings.fixAttempts(), settings.updatedBy(), settings.updatedAt());
        }
    }

    /**
     * The merge methods the repository allows, as GitHub reports them to the FACTORY account.
     *
     * @param checked false when nothing could be read; all three are then offered, because a forge that
     *     does not answer must not lock the setting. A method GitHub refuses is still caught before any
     *     merge call, when the land effect reads the same flags.
     */
    public record LandOptions(boolean checked, List<String> allowed) {
        static LandOptions unchecked() {
            return new LandOptions(false, Arrays.stream(PullRequestLander.MergeMethod.values()).map(LandSettings::wire).toList());
        }
    }

    @GET @Path("/land")
    public Land land(@PathParam("repository") UUID repository) {
        repositories.get(repository).orElseThrow(NotFoundException::new);
        return Land.of(landSettings.get(repository));
    }

    @PUT @Path("/land")
    public Land saveLand(@PathParam("repository") UUID repository, LandSettings.Input input) {
        String actor = OidcSubjects.of(identity);
        if (actor.isBlank()) throw new ForbiddenException("A verified operator identity is required");
        try {
            return Land.of(landSettings.save(repository, input, actor));
        } catch (LandSettings.Refused refused) {
            throw refused(switch (refused.reason()) {
                case "repository_unknown" -> 404;
                case "land_settings_changed" -> 409;
                default -> 400;
            }, refused.reason());
        }
    }

    @GET @Path("/land/options")
    public LandOptions landOptions(@PathParam("repository") UUID repository) {
        RepositoryView view = repositories.get(repository).orElseThrow(NotFoundException::new);
        Optional<ScmProvider> factory = accounts.resolve(repository, ProviderRole.FACTORY);
        if (factory.isEmpty()) return LandOptions.unchecked();
        // Built OUTSIDE the try, as in head(): a local client-construction fault stays a 500.
        PullRequestLander lander = clients.pullRequestLander(factory.orElseThrow());
        if (!lander.available()) return LandOptions.unchecked();
        try {
            PullRequestLander.AllowedMethods methods = lander.allowedMethods(new RepoRef(view.workspace(), view.slug()));
            if (!methods.checked()) return LandOptions.unchecked();
            return new LandOptions(true, Arrays.stream(PullRequestLander.MergeMethod.values())
                    .filter(methods.allowed()::contains).map(LandSettings::wire).toList());
        } catch (RuntimeException unreachable) {
            // Only the failure type: adapter messages carry request paths and response-body snippets.
            LOG.warnf("repository %s: the forge did not report its merge methods (%s)",
                    repository, unreachable.getClass().getSimpleName());
            return LandOptions.unchecked();
        }
    }

    /** The same {reason} body every other factory refusal uses, so the screen can say what to change. */
    private static WebApplicationException refused(int status, String reason) {
        return new WebApplicationException(Response.status(status).type(MediaType.APPLICATION_JSON)
                .entity(Map.of("reason", reason)).build());
    }
}
