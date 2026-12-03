package com.sunnysuperman.quality.maven;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.maven.plugin.logging.Log;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.google.gson.annotations.SerializedName;

final class SonarConfiguration {
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final String PROJECT_PARAM = "project";
    private static final String LANGUAGE_PARAM = "language";
    private static final String GATE_NAME_PARAM = "gateName";

    private final SonarClient client;
    private final boolean apply;
    private final boolean automatic;
    private final Log log;

    private int changes;

    SonarConfiguration(SonarClient client, boolean apply, boolean automatic, Log log) {
        this.client = client;
        this.apply = apply;
        this.automatic = automatic;
        this.log = log;
    }

    int synchronize(Path policyFile, String project, String projectName) throws IOException, InterruptedException {
        Policy policy = readPolicy(policyFile);
        Map<String, Condition> desired = indexConditions(policy.conditions());
        JavaProfile profile = findProfile(policy.javaProfile());
        updateGate(policy, project, desired);

        if (client.get("components/show", Map.of("component", project), Object.class, true) == null) {
            change("create SonarQube project " + project, "projects/create",
                    Map.of(PROJECT_PARAM, project, "name", projectName, "newCodeDefinitionType", "PREVIOUS_VERSION"));
            if (!apply) {
                return changes;
            }
        }
        assignPolicy(project, policy.name(), profile);
        return changes;
    }

    private JavaProfile findProfile(String name) throws IOException, InterruptedException {
        if (name == null) {
            return null;
        }
        Profiles profiles = client.get("qualityprofiles/search", Map.of(LANGUAGE_PARAM, "java"), Profiles.class, false);
        return profiles.profiles().stream().filter(profile -> name.equals(profile.name())).findFirst()
                .orElseThrow(() -> new IOException("SonarQube does not provide the Java quality profile " + name));
    }

    private void updateGate(Policy policy, String project, Map<String, Condition> desired)
            throws IOException, InterruptedException {
        String name = policy.name();
        Map<String, String> parameters = Map.of("name", name);
        Gate gate = client.get("qualitygates/show", parameters, Gate.class, true);
        boolean create = gate == null;
        if (create) {
            change("create quality gate " + name, "qualitygates/create", parameters);
            gate = apply ? client.get("qualitygates/show", parameters, Gate.class, false)
                    : new Gate(false, false, List.of());
        }
        if (gate.builtIn()) {
            throw new IOException("Cannot configure the built-in quality gate " + name);
        }

        Map<String, Condition> actual = indexConditions(gate.conditions());
        List<Condition> updates = desired.values().stream()
                .filter(condition -> !condition.matches(actual.get(condition.metric()))).toList();
        List<Condition> removals = actual.values().stream()
                .filter(condition -> !desired.containsKey(condition.metric())).toList();
        if (automatic && !create && (!updates.isEmpty() || !removals.isEmpty())) {
            verifyGateOwnership(policy, project, gate);
        }
        for (Condition condition : updates) {
            updateCondition(name, condition, actual.get(condition.metric()));
        }
        for (Condition condition : removals) {
            change("remove quality gate condition " + condition.metric(), "qualitygates/delete_condition",
                    Map.of("id", condition.id()));
        }
    }

    private void verifyGateOwnership(Policy policy, String project, Gate gate)
            throws IOException, InterruptedException {
        if (project.equals(policy.managedByProjectKey())) {
            return;
        }
        if (!gate.defaultGate()) {
            GateProjects assignments = client.get("qualitygates/search",
                    Map.of(GATE_NAME_PARAM, policy.name(), "selected", "selected", "page", "1", "pageSize", "2"),
                    GateProjects.class, false);
            if (assignments.results().stream().allMatch(assignment -> project.equals(assignment.key()))) {
                return;
            }
        }
        throw new IOException("Quality gate " + policy.name() + " is shared. Use a project-specific gate name"
                + " or declare the managing project with managedByProjectKey");
    }

    private void updateCondition(String gate, Condition condition, Condition previous)
            throws IOException, InterruptedException {
        Map<String, String> parameters = new LinkedHashMap<>(
                Map.of("metric", condition.metric(), "op", condition.op(), "error", condition.error()));
        if (previous == null) {
            parameters.put(GATE_NAME_PARAM, gate);
            change("add quality gate condition " + condition.metric(), "qualitygates/create_condition", parameters);
        } else {
            parameters.put("id", previous.id());
            change("update quality gate condition " + condition.metric(), "qualitygates/update_condition", parameters);
        }
    }

    private void assignPolicy(String project, String name, JavaProfile profile)
            throws IOException, InterruptedException {
        if (profile != null) {
            Profiles assigned = client.get("qualityprofiles/search",
                    Map.of(PROJECT_PARAM, project, LANGUAGE_PARAM, "java"), Profiles.class, false);
            if (assigned.profiles().stream().noneMatch(item -> profile.key().equals(item.key()))) {
                change("assign Java quality profile " + profile.name(), "qualityprofiles/add_project",
                        Map.of(PROJECT_PARAM, project, LANGUAGE_PARAM, "java", "qualityProfile", profile.name()));
            }
        }
        ProjectGate current = client.get("qualitygates/get_by_project", Map.of(PROJECT_PARAM, project),
                ProjectGate.class, false);
        if (!name.equals(current.qualityGate().name())) {
            change("assign quality gate " + name, "qualitygates/select",
                    Map.of("projectKey", project, GATE_NAME_PARAM, name));
        }
    }

    private void change(String description, String endpoint, Map<String, String> parameters)
            throws IOException, InterruptedException {
        log.info((apply ? "Apply: " : "Drift: ") + description);
        if (apply) {
            client.post(endpoint, parameters);
        }
        changes++;
    }

    private static Policy readPolicy(Path file) throws IOException {
        try (var reader = Files.newBufferedReader(file)) {
            Policy policy = JSON.fromJson(reader, Policy.class);
            if (policy == null || blank(policy.name()) || policy.conditions() == null
                    || (policy.javaProfile() != null && blank(policy.javaProfile()))) {
                throw new IOException("Invalid SonarQube policy in " + file);
            }
            return policy;
        }
    }

    private static Map<String, Condition> indexConditions(List<Condition> conditions) throws IOException {
        Map<String, Condition> indexed = new LinkedHashMap<>();
        for (Condition condition : conditions) {
            if (condition == null || blank(condition.metric()) || blank(condition.op()) || blank(condition.error())) {
                throw new IOException("A SonarQube gate condition requires metric, op and error");
            }
            if (indexed.putIfAbsent(condition.metric(), condition) != null) {
                throw new IOException("Duplicate SonarQube gate metric " + condition.metric());
            }
        }
        return indexed;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private record Policy(String name, String javaProfile, String managedByProjectKey, List<Condition> conditions) {
    }

    private record Condition(String id, String metric, String op, String error) {
        private boolean matches(Condition other) {
            return other != null && op.equals(other.op) && error.equals(other.error);
        }
    }

    private record Gate(@SerializedName("isBuiltIn") boolean builtIn, @SerializedName("isDefault") boolean defaultGate,
            List<Condition> conditions) {
    }

    private record GateAssignment(String key) {
    }

    private record GateProjects(List<GateAssignment> results) {
    }

    private record GateName(String name) {
    }

    private record ProjectGate(GateName qualityGate) {
    }

    private record JavaProfile(String key, String name) {
    }

    private record Profiles(List<JavaProfile> profiles) {
    }
}
