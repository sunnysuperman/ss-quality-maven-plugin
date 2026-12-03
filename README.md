# ss-quality-maven-plugin

共享 Java 构建质量配置。项目可以保留自己的 Maven 父 POM。扩展在 Maven 生成执行计划前合并默认配置，工具由官方 Maven 插件执行。插件支持使用 JDK 17 或更高版本编译和加载，要求 Maven 3.10 或更高的 Maven 3 版本。

## 安装和引用

在本项目运行 `mvn install`，然后在使用方 POM 的 `build/plugins` 中声明扩展。Checkstyle、OpenRewrite、Spotless 和 PMD 规则随扩展 JAR 提供。

```xml
<plugin>
    <groupId>com.sunnysuperman</groupId>
    <artifactId>ss-quality-maven-plugin</artifactId>
    <version>1.0.2</version>
    <extensions>true</extensions>
</plugin>
```

`<extensions>true</extensions>` 让 Maven 将该插件加载为构建扩展。它在项目模型读取完成后、执行计划生成前注册共享配置和阶段绑定。子项目会继承上述声明，可用 `mvn help:effective-pom` 查看最终采用的插件配置。 [Maven 构建扩展](https://maven.apache.org/guides/mini/guide-using-extensions.html)

`META-INF/sisu/javax.inject.Named` 是 Maven 使用的 Eclipse Sisu 组件索引。索引中的类名让 Maven 找到带有 `@Named` 的 `QualityLifecycleParticipant` 并调用它的生命周期回调。路径和文件名遵循 Sisu 的发现规范。 [Maven 生命周期扩展示例](https://maven.apache.org/examples/maven-3-lifecycle-extensions.html)

## 默认执行

| 工具 | 阶段 | 执行 ID |
| --- | --- | --- |
| OpenRewrite 规则解包 | `initialize` | `unpack-checkstyle-for-rewrite` |
| Sonar 扫描与连接配置加载 | `initialize` | `sonar-load-settings` |
| OpenRewrite | `generate-sources` | `apply-checkstyle-fixes` |
| Spotless 自动格式化 | `process-sources` | `format-apply` |
| 编译器 | Maven 默认生命周期 | `default-compile`、`default-testCompile` |
| AntRun / ECJ | `post-integration-test` | `eclipse-warnings` |
| Checkstyle | `verify` | `java-style-check` |
| PMD | `verify` | `pmd-verify` |
| SpotBugs | `verify` | `spotbugs-verify` |
| Spotless 检查 | `verify` | `format-check` |
| SonarQube 门禁和规则集同步（有策略文件时） | `verify` | `sonar-configure` |
| Sonar | `verify` | `sonar-verify` |

`mvn package` 和 `mvn verify` 都会运行默认的自动修复和格式化。YAML 格式化需要 Node.js。编译器与 ECJ 默认使用项目配置的 Java release，缺省为运行 Maven 的 JDK 版本。ECJ 自动检测 Java 源码和 Lombok。

本项目在 `process-sources` 使用共享 Java 格式化规则整理主源码和测试源码，并在 `verify` 运行 Spotless 和 Checkstyle 检查。可直接运行 `mvn spotless:apply` 格式化源码，或用 `mvn spotless:check` 单独检查格式。

使用方在 JDK 17 至 20 上运行 Checkstyle 12.3.1，在 JDK 21 及以上运行支持 Java 25 新语法的 Checkstyle 14.3.0。两者共用规则。PMD 采用 Maven PMD 默认规则集，允许有说明注释的空 `catch`。ECJ 对覆盖父类方法或实现接口方法时缺少 `@Override` 发出警告，忽略缺少 `serialVersionUID` 的告警。

`ss.quality.sonar.preferences` 指向 Sonar 配置目录，默认是 Maven 根目录下的 `ss-quality/sonar`。插件依次加载 `sonar.properties`、`project.properties`、`sonar-local.properties`、`project-local.properties`，后加载的文件覆盖同名属性。缺少的文件会跳过。项目可提交 `sonar.properties.example` 供手动复制，并忽略实际配置文件。连接参数也可通过 `SONAR_HOST_URL` 和 `SONAR_TOKEN` 提供。扫描器默认自动配置所需的 JRE。Eclipse m2e 读取模型时可通过 `m2e.version` 跳过命令行质量工具的默认绑定。

## 同步 SonarQube 项目策略

`sonar-configure` 默认使用 `auto` 模式。当配置目录包含 `quality-gate.json` 时，`mvn clean verify` 在 Sonar 扫描前同步门禁和规则集。JSON 的 `conditions` 包含完整门禁条件，`javaProfile` 指定要绑定的现有 Java 质量规则集。没有该文件时，扫描直接使用服务端绑定。

```json
{
  "name": "Example Full Code",
  "javaProfile": "Sonar way comprehensive",
  "conditions": [{"metric": "violations", "op": "GT", "error": "0"}]
}
```

自动同步优先使用 `SONAR_ADMIN_TOKEN`，也可以使用已有的 SonarQube 令牌。服务端有差异时，令牌须具备相应的配置权限，同步失败会中止构建。重复执行仅提交差异。

```bash
mvn clean verify
mvn ss-quality:sonar-configure -Dss.quality.sonar.sync=check
```

`check` 只读检查项目绑定和门禁条件，发现差异时返回失败。`apply` 可显式管理门禁，须提供 `SONAR_ADMIN_TOKEN`。`off` 关闭同步，`-Dsonar.skip=true` 同时跳过同步和扫描。直接执行 `ss-quality:sonar-configure` 可单独同步或核对策略。

自动模式修改服务器默认门禁或其他项目也在使用的自定义门禁条件时，要求策略文件中的 `managedByProjectKey` 等于当前项目键。共享门禁可通过此字段指定唯一的管理项目。项目仍可绑定条件已经一致的共享门禁。

## 配置文件

在项目的 `<properties>` 中声明 `ss.quality.<工具>.preferences`，或用 Maven `-D` 临时覆盖。工具需要多个文件时，用 `.preferences.<用途>` 区分。绝对路径可用 `${project.basedir}` 指向当前模块，或用 `${maven.multiModuleProjectDirectory}` 指向仓库根目录。

| 工具 | 主属性 | 其他文件属性 |
| --- | --- | --- |
| ECJ | `ss.quality.ecj.preferences`，JDT properties | 如果存在，读取模块的 `assets/quality/eclipse-compiler.properties`。 |
| OpenRewrite | `ss.quality.rewrite.preferences`，recipe YAML | `ss.quality.rewrite.preferences.checkstyle` 指定推导代码风格的 Checkstyle XML。 |
| Checkstyle | `ss.quality.checkstyle.preferences`，规则 XML | `ss.quality.checkstyle.preferences.properties`、`ss.quality.checkstyle.preferences.suppressions`、`ss.quality.checkstyle.preferences.header`。 |
| PMD | `ss.quality.pmd.preferences`，规则集 XML | `ss.quality.pmd.preferences.excludes` 指定失败排除文件。 |
| SpotBugs | `ss.quality.spotbugs.preferences`，排除过滤器 XML | `ss.quality.spotbugs.preferences.include`、`ss.quality.spotbugs.preferences.baseline`。 |
| Spotless | `ss.quality.spotless.preferences`，Java Eclipse 格式化 XML | `ss.quality.spotless.preferences.xml`、`ss.quality.spotless.preferences.json`、`ss.quality.spotless.preferences.yaml`。YAML 使用 Prettier 配置文件。 |
| Sonar | `ss.quality.sonar.preferences`，Sonar 配置目录 | 目录中的 `quality-gate.json` 定义要同步的门禁和 Java 规则集。 |

## 停用和覆盖

使用 `ss.quality.<工具>.enabled=false` 移除该工具的默认绑定。可通过 Maven `-D` 参数或项目的 `properties` 设置。可用工具名为 `compiler`、`ecj`、`rewrite`、`checkstyle`、`pmd`、`spotbugs`、`spotless`、`sonar`。`ss.quality.enabled=false` 停用扩展提供的全部配置。原生跳过参数保持兼容。关闭共享编译配置后，Maven 保留标准编译生命周期。

例如，运行 `mvn verify -DskipTests -Dss.quality.ecj.enabled=false -Dss.quality.sonar.enabled=false` 可临时停用 ECJ 和 Sonar。命令行 `-D` 优先于 POM 中的单工具设置。用 `mvn help:effective-pom` 核对工具绑定。

例如，可在子项目长期关闭 Sonar、指定自有 ECJ 规则，并覆盖 Checkstyle 规则和执行阶段。

```xml
<properties>
    <ss.quality.sonar.enabled>false</ss.quality.sonar.enabled>
    <ss.quality.ecj.preferences>${project.basedir}/quality/ecj.properties</ss.quality.ecj.preferences>
    <ss.quality.checkstyle.preferences>quality/checkstyle.xml</ss.quality.checkstyle.preferences>
</properties>
<build>
    <plugins>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-checkstyle-plugin</artifactId>
            <executions>
                <execution>
                    <id>java-style-check</id>
                    <phase>test</phase>
                </execution>
            </executions>
        </plugin>
    </plugins>
</build>
```

使用同一个执行 ID 可覆盖参数或阶段。将阶段设为 `none` 可解除该执行的绑定。替换整个配置节点或列表时，在相应节点使用 `combine.self="override"`。
