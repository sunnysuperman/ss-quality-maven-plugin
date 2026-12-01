"""Exercise the installed extension through Maven without a Spring Boot parent."""

import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from xml.etree import ElementTree as XML


PROJECT = Path(__file__).resolve().parents[2]
GROUP = "com.sunnysuperman"


def maven(directory, *arguments, expected=0):
    """Run an isolated Maven build and keep its output for assertion failures."""
    command = [os.environ.get("MAVEN_BIN", "mvn"), "-B", *arguments]
    result = subprocess.run(command, cwd=directory, text=True, capture_output=True, check=False)
    output = result.stdout + result.stderr
    assert result.returncode == expected, output
    return output


def model(directory, *flags):
    """Read the injected configuration from the actual effective Maven model."""
    filename = directory / "target" / "effective.xml"
    maven(directory, "-N", *flags, "help:effective-pom", f"-Doutput={filename}")
    effective = XML.parse(filename).getroot()
    return {
        item.findtext("{*}artifactId"): item
        for item in effective.findall("{*}build/{*}plugins/{*}plugin")
    }


def execution(plugin, name):
    return next(item for item in plugin.findall("{*}executions/{*}execution")
                if item.findtext("{*}id") == name)


def write_fixture(directory):
    """Declare the extension once and override its rules and goals in a child."""
    version = XML.parse(PROJECT / "pom.xml").getroot().findtext("{*}version")
    (directory / "pom.xml").write_text(f"""<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <groupId>fixture</groupId>
    <artifactId>quality-parent</artifactId>
    <version>1</version>
    <packaging>pom</packaging>
    <modules><module>child</module></modules>
    <properties><maven.compiler.release>17</maven.compiler.release></properties>
    <build><plugins><plugin>
        <groupId>{GROUP}</groupId>
        <artifactId>ss-quality-maven-plugin</artifactId>
        <version>{version}</version>
        <extensions>true</extensions>
    </plugin></plugins></build>
</project>
""", encoding="utf-8")
    child = directory / "child"
    source = child / "src/main/java/fixture"
    source.mkdir(parents=True)
    (source / "Example.java").write_text(
        "package fixture;\nimport java.util.List;\npublic final class Example { }\n", encoding="utf-8")
    (child / "ecj.properties").write_text(
        "org.eclipse.jdt.core.compiler.problem.unusedImport=ignore\n", encoding="utf-8")
    (child / "spotbugs-filter.xml").write_text("<FindBugsFilter/>\n", encoding="utf-8")
    (child / "checkstyle.xml").write_text("""<!DOCTYPE module PUBLIC
    "-//Checkstyle//DTD Checkstyle Configuration 1.3//EN"
    "https://checkstyle.org/dtds/configuration_1_3.dtd">
<module name="Checker"/>
""", encoding="utf-8")
    (child / "pom.xml").write_text("""<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <parent>
        <groupId>fixture</groupId>
        <artifactId>quality-parent</artifactId>
        <version>1</version>
    </parent>
    <artifactId>quality-child</artifactId>
    <properties>
        <ss.quality.sonar.enabled>false</ss.quality.sonar.enabled>
        <ss.quality.ecj.preferences>${project.basedir}/ecj.properties</ss.quality.ecj.preferences>
        <ss.quality.checkstyle.preferences>checkstyle.xml</ss.quality.checkstyle.preferences>
        <ss.quality.spotbugs.preferences>${project.basedir}/spotbugs-filter.xml</ss.quality.spotbugs.preferences>
    </properties>
    <build><plugins>
        <plugin>
            <artifactId>maven-checkstyle-plugin</artifactId>
            <executions><execution>
                <id>java-style-check</id>
                <phase>test</phase>
            </execution></executions>
        </plugin>
        <plugin>
            <artifactId>maven-pmd-plugin</artifactId>
            <executions><execution><id>pmd-verify</id><phase>none</phase></execution></executions>
        </plugin>
        <plugin>
            <artifactId>maven-compiler-plugin</artifactId>
            <configuration><compilerArgs combine.children="append">
                <arg>-Xlint:unchecked</arg>
            </compilerArgs></configuration>
        </plugin>
    </plugins></build>
</project>
""", encoding="utf-8")
    return child


def verify(directory):
    """Check lifecycle order, inheritance, selective disabling and real goal execution."""
    child = write_fixture(directory)
    defaults = model(directory)
    verify_order = [
        name for name, plugin in defaults.items()
        if any(item.findtext("{*}phase") == "verify" for item in plugin.findall("{*}executions/{*}execution"))
    ]
    assert verify_order == [
        "maven-checkstyle-plugin", "maven-pmd-plugin", "spotbugs-maven-plugin",
        "spotless-maven-plugin", "sonar-maven-plugin",
    ]
    assert execution(defaults["maven-antrun-plugin"], "eclipse-warnings").findtext("{*}phase") == "post-integration-test"
    assert defaults["spotbugs-maven-plugin"].find("{*}configuration/{*}excludeFilterFile") is None
    assert prettier(defaults).find("{*}configFile") is None
    assert prettier(defaults).findtext("{*}config/{*}tabWidth") == "2"

    effective = model(child, "-Dss.quality.rewrite.enabled=false", "-Dss.quality.spotless.enabled=false")
    for disabled in ("sonar-maven-plugin", "properties-maven-plugin", "rewrite-maven-plugin",
                     "maven-dependency-plugin", "spotless-maven-plugin"):
        assert disabled not in effective
    check = execution(effective["maven-checkstyle-plugin"], "java-style-check")
    assert check.findtext("{*}phase") == "test"
    assert check.findtext("{*}configuration/{*}configLocation") == "checkstyle.xml"
    assert check.findtext("{*}configuration/{*}includeTestSourceDirectory") == "true"
    assert execution(effective["maven-pmd-plugin"], "pmd-verify").findtext("{*}phase") == "none"
    compile_task = execution(effective["maven-compiler-plugin"], "default-compile")
    args = compile_task.findall("{*}configuration/{*}compilerArgs/{*}arg")
    assert [arg.text for arg in args] == ["-Xlint:deprecation,removal", "-Werror", "-Xlint:unchecked"]
    assert compile_task.findtext("{*}configuration/{*}release") == "17"
    assert Path(effective["spotbugs-maven-plugin"].findtext("{*}configuration/{*}excludeFilterFile")) == (
        child / "spotbugs-filter.xml").resolve()
    assert "maven-checkstyle-plugin" not in model(directory, "-Dss.quality.enabled=false")

    output = maven(child, "-DskipTests", "-Dss.quality.rewrite.enabled=false",
                   "-Dss.quality.spotless.enabled=false", "verify")
    assert ":check (java-style-check)" in output and ":run (eclipse-warnings)" in output
    assert ":check (pmd-verify)" not in output and ":sonar (sonar-verify)" not in output
    verify_file_overrides(child)
    verify_switches(directory, child)
    verify_bundled_rules(directory)

    # Without extension registration, Maven must not add the shared tool bindings.
    parent = directory / "pom.xml"
    parent.write_text(parent.read_text(encoding="utf-8").replace(
        "<extensions>true</extensions>", "<extensions>false</extensions>"), encoding="utf-8")
    assert "maven-checkstyle-plugin" not in model(directory)


def prettier(plugins):
    return plugins["spotless-maven-plugin"].find("{*}configuration/{*}yaml/{*}prettier")


def verify_bundled_rules(parent):
    """Run the bundled style assets and analyzer rules in a standalone consumer."""
    directory = parent / "standalone"
    source = directory / "src/main/java/fixture"
    source.mkdir(parents=True)
    pom = (parent / "pom.xml").read_text(encoding="utf-8")
    (directory / "pom.xml").write_text(
        pom.replace("    <packaging>pom</packaging>\n", "")
        .replace("    <modules><module>child</module></modules>\n", ""),
        encoding="utf-8",
    )
    example = source / "Example.java"
    example.write_text("""package fixture;

import java.io.Serializable;

public final class Example implements Serializable {
    public int parse(String value) {
        if (value == null)
            return 0;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            // Non-numeric values also use the fallback.
        }
        return 0;
    }

    private final String name = "example";

    public String name() {
        return name;
    }
}
""", encoding="utf-8")
    output = maven(directory, "-Dsonar.skip=true", "verify")
    for goal in ("apply-checkstyle-fixes", "format-apply", "eclipse-warnings", "java-style-check", "pmd-verify"):
        assert f"({goal})" in output
    formatted = example.read_text(encoding="utf-8")
    assert "if (value == null) {" in formatted
    assert formatted.index("private final String name") < formatted.index("public int parse")

    no_comment = formatted.replace("            // Non-numeric values also use the fallback.\n", "")
    unused_local = no_comment.replace("int parse(String value) {", "int parse(String value) {\n        int count = 0;")
    example.write_text(unused_local, encoding="utf-8")
    output = maven(directory, "pmd:check", expected=1)
    assert "EmptyCatchBlock" in output and "UnusedLocalVariable" in output, output

    example.write_text(formatted.replace("public String name()", "public String toString()"), encoding="utf-8")
    output = maven(directory, "antrun:run@eclipse-warnings", expected=1)
    assert "should be tagged with @Override" in output

    # Interface implementations require the same @Override check as superclass overrides.
    implements_named = formatted.replace("implements Serializable {", "implements Serializable, Named {")
    example.write_text(implements_named + "\ninterface Named {\n    String name();\n}\n", encoding="utf-8")
    output = maven(directory, "antrun:run@eclipse-warnings", expected=1)
    assert "should be tagged with @Override" in output and "overrides a superinterface method" in output


def verify_switches(parent, child):
    """Select tools with properties without registering quality profiles in Maven."""
    flags = ("-Dss.quality.ecj.enabled=false", "-Dss.quality.sonar.enabled=true")
    tools = model(child, *flags)
    assert "maven-antrun-plugin" not in tools and "sonar-maven-plugin" in tools
    assert "- ss-quality-" not in maven(child, *flags, "help:active-profiles")

    compiler = model(child, "-Dss.quality.compiler.enabled=false")["maven-compiler-plugin"]
    args = execution(compiler, "default-compile").findall("{*}configuration/{*}compilerArgs/{*}arg")
    assert [arg.text for arg in args] == ["-Xlint:unchecked"]

    old = model(parent, "-Dmountain.ecj.preferences=ignored.properties")
    ecj = execution(old["maven-antrun-plugin"], "eclipse-warnings")
    preferences = ecj.find("{*}configuration/{*}target/{*}available").get("file")
    assert Path(preferences) == (parent / "assets/quality/eclipse-compiler.properties").resolve()


def verify_file_overrides(child):
    """Override file parameters with -D and exercise a custom Prettier file."""
    (child / "prettier.json").write_text('{"tabWidth": 4}\n', encoding="utf-8")
    yaml = child / "example.yml"
    yaml.write_text("outer:\n  nested: true\n", encoding="utf-8")

    plugins = model(
        child, "-Dss.quality.sonar.enabled=true", "-Dss.quality.checkstyle.preferences=other.xml",
        "-Dss.quality.rewrite.preferences=rewrite-custom.yml", "-Dss.quality.pmd.preferences=pmd-custom.xml",
        "-Dss.quality.sonar.preferences=sonar-project.properties",
        "-Dss.quality.sonar.preferences.local=sonar-local.properties",
        "-Dss.quality.spotless.preferences=java-custom.xml",
        "-Dss.quality.spotless.preferences.xml=xml-custom.prefs",
        "-Dss.quality.spotless.preferences.json=json-custom.prefs",
        "-Dss.quality.spotless.preferences.yaml=prettier.json",
    )
    check = execution(plugins["maven-checkstyle-plugin"], "java-style-check")
    assert check.findtext("{*}configuration/{*}configLocation") == "other.xml"
    assert plugins["rewrite-maven-plugin"].findtext("{*}configuration/{*}configLocation") == "rewrite-custom.yml"
    assert plugins["maven-pmd-plugin"].findtext("{*}configuration/{*}rulesets/{*}ruleset") == "pmd-custom.xml"
    spotless = plugins["spotless-maven-plugin"].find("{*}configuration")
    assert spotless.findtext("{*}java/{*}eclipse/{*}file") == "java-custom.xml"
    wtp_files = spotless.findall("{*}formats/{*}format/{*}eclipseWtp/{*}files/{*}file")
    assert [file.text for file in wtp_files] == ["xml-custom.prefs", "json-custom.prefs"]
    assert prettier(plugins).findtext("{*}configFile") == "prettier.json"
    assert prettier(plugins).find("{*}config") is None
    for name, path in (("shared-sonar-settings", "sonar-project.properties"),
                       ("local-sonar-settings", "sonar-local.properties")):
        settings = execution(plugins["properties-maven-plugin"], name)
        assert settings.findtext("{*}configuration/{*}files/{*}file") == path

    maven(child, "-Dss.quality.spotless.preferences.yaml=prettier.json",
          r"-DspotlessFiles=.*example\.yml", "spotless:apply")
    formatted = yaml.read_text(encoding="utf-8")
    assert formatted == "outer:\n    nested: true\n", repr(formatted)

    output = maven(child, "-DskipTests", "-Dss.quality.rewrite.enabled=false",
                   "-Dss.quality.spotless.enabled=false", "-Dss.quality.sonar.enabled=true",
                   "-Dsonar.skip=true", "verify")
    assert "sonar.skip = true: Skipping analysis" in output


if __name__ == "__main__":
    with TemporaryDirectory(prefix="ss-quality-it-") as temporary:
        verify(Path(temporary))
    print("Shared quality plugin integration checks passed.")
