package com.sunnysuperman.quality.maven;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

import com.google.gson.JsonParseException;

/** Applies or checks the repository's SonarQube policy before analysis. */
@Mojo(name = "sonar-configure", threadSafe = true)
public final class SonarConfigurationMojo extends AbstractMojo {
    private static final String APPLY_MODE = "apply";

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${session}", readonly = true, required = true)
    private MavenSession session;

    /** Selects auto, off, check, or apply. */
    @Parameter(property = "ss.quality.sonar.sync", defaultValue = "auto")
    private String mode;

    @Parameter(property = "sonar.skip", defaultValue = "false")
    private boolean skip;

    @Parameter(property = SonarSettingsFiles.PREFERENCES, defaultValue = SonarSettingsFiles.DEFAULT_DIRECTORY)
    private String preferences;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip || !project.isExecutionRoot() || "off".equals(mode)) {
            return;
        }
        boolean automatic = "auto".equals(mode);
        boolean apply = automatic || APPLY_MODE.equals(mode);
        if (!apply && !"check".equals(mode)) {
            throw new MojoFailureException("ss.quality.sonar.sync must be auto, off, check, or apply");
        }
        try {
            Path directory = SonarSettingsFiles.directory(session, project, preferences);
            Path gate = directory.resolve("quality-gate.json");
            if (automatic && Files.notExists(gate)) {
                return;
            }
            synchronize(gate, readSettings(directory), apply, automatic);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Interrupted while configuring SonarQube", e);
        } catch (IOException | IllegalArgumentException | JsonParseException e) {
            throw new MojoExecutionException("Cannot configure SonarQube: " + e.getMessage());
        }
    }

    private void synchronize(Path gate, Properties settings, boolean apply, boolean automatic)
            throws IOException, InterruptedException, MojoFailureException {
        String projectKey = settings.getProperty("sonar.projectKey");
        if (projectKey == null || projectKey.isBlank()) {
            throw new MojoFailureException("Set sonar.projectKey to identify the project to configure");
        }
        String url = firstConfigured(settings.getProperty("sonar.host.url"), System.getenv("SONAR_HOST_URL"));
        String adminToken = System.getenv("SONAR_ADMIN_TOKEN");
        boolean explicitApply = APPLY_MODE.equals(mode);
        String token = explicitApply ? adminToken
                : firstConfigured(adminToken, settings.getProperty("sonar.token"), System.getenv("SONAR_TOKEN"));
        if (token == null || token.isBlank()) {
            throw new MojoFailureException(explicitApply ? "Set SONAR_ADMIN_TOKEN to apply the SonarQube policy"
                    : "Set a SonarQube token to configure or check the SonarQube policy");
        }
        SonarClient client = new SonarClient(url, token);
        int changes = new SonarConfiguration(client, apply, automatic, getLog()).synchronize(gate, projectKey,
                settings.getProperty("sonar.projectName", project.getName()));
        if (!apply && changes > 0) {
            throw new MojoFailureException("SonarQube policy differs from the repository in " + changes + " place(s)");
        }
        getLog().info(apply ? "SonarQube policy synchronized (" + changes + " change(s))"
                : "SonarQube policy matches the repository");
    }

    private Properties readSettings(Path directory) throws IOException {
        Properties settings = SonarSettingsFiles.read(directory);
        settings.putAll(project.getProperties());
        settings.putAll(session.getUserProperties());
        return settings;
    }

    private static String firstConfigured(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
