package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.AgentInternet;
import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitRefusedException;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * A repository's internet setting, turned into what its unit's proxies let through. A unit whose agent talks to the
 * vendor itself has one egress proxy, so the setting replaces its policy; a unit with a model proxy keeps that policy and
 * gets a web proxy beside it. With no setting the agent keeps what the deployment gave it.
 */
record AgentInternetAccess(AgentInternet setting) {

    /** There is nothing to enforce a list with, and no record of what an open run asked for. */
    static final String NEEDS_EGRESS_PROXY = "agent_internet_needs_egress_proxy";

    /**
     * Only a unit that writes code carries it. A review, a specification and a plan never do, whatever the command says: a
     * review may hold a stranger's code.
     */
    static AgentInternetAccess of(RunCommand.ExecuteRun command, UnitTopology topology) {
        return new AgentInternetAccess(topology.writesCode() ? command.agentInternet() : null);
    }

    /** The unit's egress policy: the deployment's, or for an agent with no model proxy what the setting makes of it. */
    EgressPolicy egress(EgressPolicy deployment, AgentCredential credential) {
        if (setting == null) {
            return deployment;
        }
        if (!deployment.proxiesTheAgent()) {
            throw new IllegalArgumentException(NEEDS_EGRESS_PROXY);
        }
        if (credential.route() != null) {
            return deployment;
        }
        Set<String> hosts = new LinkedHashSet<>(deployment.hosts());
        hosts.addAll(setting.hosts());
        return new EgressPolicy(setting.mode() == AgentInternet.Mode.OPEN ? EgressPolicy.Mode.REPORT
                : EgressPolicy.Mode.ENFORCE, hosts);
    }

    /** {@code unit} with a web proxy when the setting opens something its model proxy does not. */
    RunUnitSpec attachWeb(RunUnitSpec unit) {
        if (setting == null || unit.modelProxy() == null || setting.mode() == AgentInternet.Mode.OFF) {
            return unit;
        }
        return unit.withWeb(setting.mode() == AgentInternet.Mode.OPEN
                ? new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of())
                : new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.copyOf(setting.hosts())));
    }

    /**
     * {@link #attachWeb} for a unit whose agent had the deployment's internet before its credential moved to a model
     * proxy. With no setting, a deployment that only records keeps every host open through a web proxy, so a build can
     * still download its packages. One that enforces opened the harness's hosts alone, and those are the model proxy's.
     */
    RunUnitSpec attachWebKeepingInstalled(RunUnitSpec unit) {
        if (setting != null || unit.modelProxy() == null || unit.egress().mode() != EgressPolicy.Mode.REPORT) {
            return attachWeb(unit);
        }
        return unit.withWeb(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()));
    }

    /**
     * What the check commands of a build with this setting may reach. They run the code the agent wrote, so the same
     * setting governs them. A list or an open setting needs a proxy for the attempt, which a deployment with the egress
     * proxy switched off has not.
     *
     * @throws UnitRefusedException {@link #NEEDS_EGRESS_PROXY}, named by a short code so the worker may log it
     */
    CheckInternet forChecks(String runId, EgressPolicy.Mode deployment) {
        if (setting == null) {
            return CheckInternet.AS_INSTALLED;
        }
        if (setting.mode() == AgentInternet.Mode.OFF) {
            return CheckInternet.CLOSED;
        }
        if (deployment == EgressPolicy.Mode.OFF) {
            throw new UnitRefusedException(runId, NEEDS_EGRESS_PROXY);
        }
        return CheckInternet.through(setting.mode() == AgentInternet.Mode.OPEN
                ? new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of())
                : new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.copyOf(setting.hosts())));
    }

    /**
     * The harness's own hosts, for a unit whose one proxy serves the model and the setting alike: every other host is
     * then the setting's. Null when the proxies tell the two apart, or there is no setting.
     */
    Set<String> sharedWith(EgressPolicy deployment, AgentCredential credential) {
        return setting == null || credential.route() != null ? null : deployment.hosts();
    }
}
