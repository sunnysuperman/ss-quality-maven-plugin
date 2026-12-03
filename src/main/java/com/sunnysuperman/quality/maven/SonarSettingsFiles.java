package com.sunnysuperman.quality.maven;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;

final class SonarSettingsFiles {
    static final String PREFERENCES = "ss.quality.sonar.preferences";
    static final String DEFAULT_DIRECTORY = "ss-quality/sonar";
    private static final List<String> PROPERTY_FILES = List.of("sonar.properties", "project.properties",
            "sonar-local.properties", "project-local.properties");

    private SonarSettingsFiles() {
    }

    static Path directory(MavenSession session, MavenProject project, String preferences) throws IOException {
        File root = session.getRequest().getMultiModuleProjectDirectory();
        Path directory = (root == null ? project.getBasedir() : root).toPath().resolve(preferences).normalize();
        if (Files.exists(directory) && !Files.isDirectory(directory)) {
            throw new IOException(PREFERENCES + " must point to a directory: " + directory);
        }
        return directory;
    }

    static Properties read(Path directory) throws IOException {
        Properties settings = new Properties();
        for (String filename : PROPERTY_FILES) {
            Path file = directory.resolve(filename);
            if (!Files.notExists(file)) {
                try (var reader = Files.newBufferedReader(file)) {
                    settings.load(reader);
                }
            }
        }
        return settings;
    }
}
