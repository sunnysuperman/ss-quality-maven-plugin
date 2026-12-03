package com.sunnysuperman.quality.maven;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;

import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/** Loads SonarQube scanner settings into the Maven project. */
@Mojo(name = "sonar-load-settings", threadSafe = true)
public final class SonarSettingsMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${session}", readonly = true, required = true)
    private MavenSession session;

    @Parameter(property = SonarSettingsFiles.PREFERENCES, defaultValue = SonarSettingsFiles.DEFAULT_DIRECTORY)
    private String preferences;

    @Override
    public void execute() throws MojoExecutionException {
        try {
            Path directory = SonarSettingsFiles.directory(session, project, preferences);
            Properties settings = SonarSettingsFiles.read(directory);
            project.getProperties().putAll(settings);
            getLog().info("Loaded " + settings.size() + " SonarQube properties from " + directory);
        } catch (IOException | IllegalArgumentException e) {
            throw new MojoExecutionException("Cannot load SonarQube settings: " + e.getMessage());
        }
    }
}
