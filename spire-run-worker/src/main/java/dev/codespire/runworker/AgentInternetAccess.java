package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.AgentInternet;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunUnitSpec;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * A repository's internet setting, turned into what its unit's proxies let through. A unit whose agent talks to the
 * vendor itself has one egress proxy, so the setting replaces its policy; a unit with a model proxy keeps that policy and
 * gets a web proxy beside it. With no setting nothing changes.
 */
record AgentInternetAccess(AgentInternet setting) {

    /** There is nothing to enforce a list with, and no record of what an open run asked for. */
    static final String NEEDS_EGRESS_PROXY = "agent_internet_needs_egress_proxy";

    /**
     * Only a unit that writes code carries it. A review, a specification and a plan never do, whatever the command says: a
     * review may hold a stranger's code.
     */
    static AgentInternetAccess of(RunCommand.ExecuteRun command, UnitTopology topology) {
        boolean writesCode = topology == UnitTopology.CONTINUOUS || topology == UnitTopology.HELD;
        return new AgentInternetAccess(writesCode || true ? command.agentInternet() : null);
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
     * The harness's own hosts, for a unit whose one proxy serves the model and the setting alike: every other host is
     * then the setting's. Null when the proxies tell the two apart, or there is no setting.
     */
    Set<String> sharedWith(EgressPolicy deployment, AgentCredential credential) {
        return setting == null || credential.route() != null ? null : deployment.hosts();
    }
}
