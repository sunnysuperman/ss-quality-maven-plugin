package com.sunnysuperman.quality.maven;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;

import org.apache.maven.AbstractMavenLifecycleParticipant;
import org.apache.maven.MavenExecutionException;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Build;
import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.PluginExecution;
import org.apache.maven.model.PluginManagement;
import org.apache.maven.model.Profile;
import org.apache.maven.model.building.DefaultModelBuildingRequest;
import org.apache.maven.model.building.ModelProblem;
import org.apache.maven.model.interpolation.ModelInterpolator;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.apache.maven.model.merge.MavenModelMerger;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.codehaus.plexus.util.xml.pull.XmlPullParserException;

/**
 * Adds the shared tool bindings before Maven calculates the reactor execution
 * plan.
 */
@Named("ss-quality")
@Singleton
public final class QualityLifecycleParticipant extends AbstractMavenLifecycleParticipant {
    private static final String PLUGIN_KEY = "com.sunnysuperman:ss-quality-maven-plugin";
    private static final String JAVA_RELEASE = "ss.quality.java.release";

    private final ModelInterpolator interpolator;
    private final PluginMerger merger = new PluginMerger();

    @Inject
    public QualityLifecycleParticipant(ModelInterpolator interpolator) {
        this.interpolator = interpolator;
    }

    @Override
    public void afterProjectsRead(MavenSession session) throws MavenExecutionException {
        try (InputStream defaultsStream = resource("/quality-defaults.xml");
                InputStream versionStream = resource(
                        "/META-INF/maven/com.sunnysuperman/ss-quality-maven-plugin/pom.properties")) {
            Model defaults = new MavenXpp3Reader().read(defaultsStream);
            Properties pluginProperties = new Properties();
            pluginProperties.load(versionStream);
            String version = pluginProperties.getProperty("version");

            for (MavenProject project : session.getProjects()) {
                Plugin extension = project.getPlugin(PLUGIN_KEY);
                if (extension != null && extension.isExtensions() && version.equals(extension.getVersion())
                        && enabled(session, project, "ss.quality.enabled")) {
                    applyDefaults(session, project, defaults, version);
                }
            }
        } catch (IOException | XmlPullParserException exception) {
            throw new MavenExecutionException("Cannot load ss-quality Maven configuration", exception);
        }
    }

    private void applyDefaults(MavenSession session, MavenProject project, Model defaults, String version)
            throws MavenExecutionException {
        Model interpolated = interpolateDefaults(session, project, defaults, version);
        Build build = project.getBuild();
        PluginManagement management = build.getPluginManagement();
        if (management == null) {
            management = new PluginManagement();
            build.setPluginManagement(management);
        }

        Map<String, Plugin> active = new LinkedHashMap<>(build.getPluginsAsMap());
        Map<String, Plugin> managed = new LinkedHashMap<>(management.getPluginsAsMap());
        List<Plugin> sharedBindings = new ArrayList<>();
        for (Profile toolGroup : interpolated.getProfiles()) {
            String tool = toolGroup.getId();
            boolean compiler = "compiler".equals(tool);
            boolean bindTool = enabled(session, project, "ss.quality." + tool + ".enabled")
                    && (compiler || property(session, project, "m2e.version") == null);
            if (compiler && !bindTool) {
                continue;
            }
            for (Plugin toolDefaults : toolGroup.getBuild().getPlugins()) {
                String key = toolDefaults.getKey();
                Plugin managedOverride = managed.get(key);
                managed.put(key, merger.withDefaults(managedOverride, withoutBindings(toolDefaults)));
                if (bindTool && (!compiler || active.containsKey(key))) {
                    // Active plugins already include the project's pluginManagement values.
                    Plugin configured = active.getOrDefault(key, managedOverride);
                    sharedBindings.add(merger.withDefaults(configured, toolDefaults));
                    active.remove(key);
                }
            }
        }

        sharedBindings.addAll(active.values());
        build.setPlugins(sharedBindings);
        build.flushPluginMap();
        management.setPlugins(new ArrayList<>(managed.values()));
        management.flushPluginMap();

        Properties projectProperties = project.getProperties();
        interpolated.getProperties().forEach(projectProperties::putIfAbsent);
    }

    private Model interpolateDefaults(MavenSession session, MavenProject project, Model defaults, String version)
            throws MavenExecutionException {
        Model context = project.getModel().clone();
        Properties properties = context.getProperties();
        if (Runtime.version().feature() >= 21) {
            properties.putIfAbsent("checkstyle.version",
                    defaults.getProperties().getProperty("checkstyle.java21.version"));
        }
        defaults.getProperties().forEach(properties::putIfAbsent);
        properties.putIfAbsent(JAVA_RELEASE, javaRelease(session, project));
        properties.setProperty("ss.quality.plugin.version", version);
        context.setProfiles(defaults.clone().getProfiles());
        preparePreferences(context, session);
        context.getBuild().setPlugins(new ArrayList<>());
        context.getBuild().setPluginManagement(null);
        DefaultModelBuildingRequest request = new DefaultModelBuildingRequest()
                .setSystemProperties(session.getSystemProperties()).setUserProperties(session.getUserProperties());
        List<String> errors = new ArrayList<>();
        Model result = interpolator.interpolateModel(context, project.getBasedir(), request, problem -> {
            if (problem.getSeverity() != ModelProblem.Severity.WARNING) {
                errors.add(problem.getMessage());
            }
        });
        if (!errors.isEmpty()) {
            throw new MavenExecutionException(
                    "Cannot interpolate ss-quality Maven configuration: " + String.join(", ", errors),
                    project.getFile());
        }
        return result;
    }

    private static void preparePreferences(Model context, MavenSession session) {
        Properties preferences = new Properties(context.getProperties());
        preferences.putAll(session.getSystemProperties());
        preferences.putAll(session.getUserProperties());
        for (Profile profile : context.getProfiles()) {
            for (Plugin plugin : profile.getBuild().getPlugins()) {
                if (plugin.getConfiguration() instanceof Xpp3Dom configuration) {
                    removeUnsetPreferences(configuration, preferences);
                }
            }
        }
    }

    private static void removeUnsetPreferences(Xpp3Dom configuration, Properties preferences) {
        for (Xpp3Dom child : configuration.getChildren()) {
            String expression = child.getValue();
            if (expression != null && expression.startsWith("${ss.quality.") && expression.endsWith("}")
                    && expression.contains(".preferences")) {
                String property = expression.substring(2, expression.length() - 1);
                if (preferences.getProperty(property, "").isBlank()) {
                    configuration.removeChild(child);
                }
            } else {
                removeUnsetPreferences(child, preferences);
            }
        }

        // Spotless gives inline Prettier settings precedence over options read from a
        // file.
        Xpp3Dom inline = configuration.getChild("config");
        if ("prettier".equals(configuration.getName()) && inline != null
                && configuration.getChild("configFile") != null) {
            configuration.removeChild(inline);
        }
    }

    private static Plugin withoutBindings(Plugin defaults) {
        Plugin managed = defaults.clone();
        for (PluginExecution execution : managed.getExecutions()) {
            execution.setPhase(null);
            execution.getGoals().clear();
        }
        return managed;
    }

    private static String javaRelease(MavenSession session, MavenProject project) {
        for (String name : List.of("maven.compiler.release", "java.version", "maven.compiler.target")) {
            String value = property(session, project, name);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return Integer.toString(Runtime.version().feature());
    }

    private static boolean enabled(MavenSession session, MavenProject project, String name) {
        return !"false".equalsIgnoreCase(property(session, project, name));
    }

    private static String property(MavenSession session, MavenProject project, String name) {
        return session.getUserProperties().getProperty(name,
                session.getSystemProperties().getProperty(name, project.getProperties().getProperty(name)));
    }

    private static InputStream resource(String name) throws IOException {
        InputStream stream = QualityLifecycleParticipant.class.getResourceAsStream(name);
        if (stream == null) {
            throw new IOException("Missing plugin resource " + name);
        }
        return stream;
    }

    private static final class PluginMerger extends MavenModelMerger {
        private Plugin withDefaults(Plugin configured, Plugin defaults) {
            Plugin merged;
            if (configured != null) {
                merged = configured.clone();
                mergePlugin(merged, defaults.clone(), false, Map.of());
            } else {
                merged = defaults.clone();
            }

            Map<String, PluginExecution> existing = configured == null ? Map.of() : configured.getExecutionsAsMap();
            for (PluginExecution execution : merged.getExecutions()) {
                // Effective executions already contain the project's plugin-wide configuration.
                Object inherited = existing.containsKey(execution.getId()) ? defaults.getConfiguration()
                        : merged.getConfiguration();
                if (inherited instanceof Xpp3Dom configuration) {
                    execution.setConfiguration(
                            Xpp3Dom.mergeXpp3Dom((Xpp3Dom) execution.getConfiguration(), new Xpp3Dom(configuration)));
                }
            }
            return merged;
        }
    }
}
