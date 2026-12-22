/*
 * Copyright (c) 2021, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * The Universal Permissive License (UPL), Version 1.0
 *
 * Subject to the condition set forth below, permission is hereby granted to any
 * person obtaining a copy of this software, associated documentation and/or
 * data (collectively the "Software"), free of charge and under any and all
 * copyright rights in the Software, and any and all patent rights owned or
 * freely licensable by each licensor hereunder covering either (i) the
 * unmodified Software as contributed to or provided by such licensor, or (ii)
 * the Larger Works (as defined below), to deal in both
 *
 * (a) the Software, and
 *
 * (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
 * one is included with the Software each a "Larger Work" to which the Software
 * is contributed by such licensors),
 *
 * without restriction, including without limitation the rights to copy, create
 * derivative works of, display, perform, and distribute the Software and make,
 * use, sell, offer for sale, import, export, have made, and have sold the
 * Software and the Larger Work(s), and to sublicense the foregoing rights on
 * either these or other terms.
 *
 * This license is subject to the following condition:
 *
 * The above copyright notice and either this complete permission notice or at a
 * minimum a reference to the UPL must be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package org.graalvm.buildtools.gradle

import org.graalvm.buildtools.gradle.fixtures.AbstractFunctionalTest
import org.graalvm.buildtools.gradle.fixtures.FileUtils
import org.gradle.api.logging.LogLevel
import spock.lang.Issue
import spock.lang.Unroll

import java.nio.file.Files
import java.nio.file.Path

class NativeConfigRepoFunctionalTest extends AbstractFunctionalTest {

    @Unroll
    def "can build a native image using native configuration from a #label"() {
        given:
        withSample("native-config-integration")

        switch (format) {
            case 'dir':
                break
            case 'zip':
                run 'configZip'
                break
            default:
                run "config${format.split('[.]').collect {it.capitalize()}.join("")}"
        }

        when:
        def extension = format == 'dir' ? '' : format
        run 'nativeRun', "-D${NativeImagePlugin.CONFIG_REPO_LOGLEVEL}=${LogLevel.LIFECYCLE}", "-Dextension=$extension"

        then:
        tasks {
            succeeded ':jar', ':nativeCompile', ':nativeRun'
        }

        then:
        outputContains "Hello, from reflection!"

        and: "identifies the selected metadata repository source"
        // Gradle output identifies the selected metadata repository source. §FS-resources-and-metadata.3.
        outputContains "Using GraalVM reachability metadata repository from " +
                file("config-directory${extension ? '.' + extension : ''}").canonicalFile.toURI().toASCIIString()

        and: "doesn't find a configuration directory for the current version"
        outputContains "[graalvm reachability metadata repository for org.graalvm.internal:library-with-reflection:1.5]: Configuration directory not found. Trying latest version."

        and: "but finds one thanks to the latest configuration field"
        outputContains "[graalvm reachability metadata repository for org.graalvm.internal:library-with-reflection:1.5]: Configuration directory is org.graalvm.internal" + File.separator + "library-with-reflection" + File.separator + "1"

        where:
        format   | label
        'dir'  | "flat directory"
        'zip'    | 'zip file'
        'tar.gz' | 'tar.gz file'
        'tar.bz2' | 'tar.bz2 file'
    }

    // Protects custom binary runtime classpath and metadata exclusions through argument files.
    // §FS-plugin-model.4 §FS-native-tasks.1 §FS-native-invocation.4 §FS-resources-and-metadata.6
    @Issue("https://github.com/graalvm/native-build-tools/issues/478")
    def "custom binary uses runtime classpath and metadata exclusions"() {
        given:
        withSample("native-config-integration")

        buildFile << """
graalvmNative {
    useArgFile = true
    binaries {
        qa {
            imageName = 'native-config-integration-qa'
            mainClass = 'org.graalvm.example.Application'
            verbose = true
        }
    }
}
        """

        when:
        run 'nativeQaRun', "-D${NativeImagePlugin.CONFIG_REPO_LOGLEVEL}=${LogLevel.LIFECYCLE}", '--info'

        then:
        tasks {
            succeeded ':jar', ':nativeQaCompile', ':nativeQaRun'
        }

        and:
        outputContains "Hello, from reflection!"
        def nativeImageArgs = nativeImageArgsFor("nativeQaCompile")
        nativeImageArgs.contains("--exclude-config")
        nativeImageArgs.any { it.contains("library-with-reflection-1.5.jar") }
    }

    def "can exclude a dependency from native configuration"() {
        given:
        withSample("native-config-integration")

        buildFile << """
graalvmNative {
    metadataRepository {
        excludedModules.add("org.graalvm.internal:library-with-reflection")
    }
}
        """

        when:
        run 'nativeRun', "-D${NativeImagePlugin.CONFIG_REPO_LOGLEVEL}=${LogLevel.LIFECYCLE}"

        then:
        tasks {
            succeeded ':jar', ':nativeCompile', ':nativeRun'
        }

        then:
        outputContains "Reflection failed"

        and: "doesn't look for a configuration directory for the current version"
        outputDoesNotContain "[graalvm reachability metadata repository for org.graalvm.internal:library-with-reflection:1.5]: Configuration directory not found. Trying latest version."
    }

    def "can force a dependency to a specific config version"() {
        given:
        withSample("native-config-integration")

        buildFile << """
graalvmNative {
    metadataRepository {
        moduleToConfigVersion.put("org.graalvm.internal:library-with-reflection", "2")
    }
}
        """

        when:
        run 'nativeRun', "-D${NativeImagePlugin.CONFIG_REPO_LOGLEVEL}=${LogLevel.LIFECYCLE}"

        then:
        tasks {
            succeeded ':jar', ':nativeCompile', ':nativeRun'
        }

        then:
        outputContains "Reflection failed"

        and: "looks for specific configuration version"
        outputContains "[graalvm reachability metadata repository for org.graalvm.internal:library-with-reflection:1.5]: Configuration is forced to version 2"
    }

    // Metadata from another major line warns at Gradle's default log level. §FS-resources-and-metadata.3.
    def "warns when the latest metadata comes from another major version line"() {
        given:
        withSample("native-config-integration")
        moveRepositoryMetadataToMajorLine2()

        when:
        run 'collectReachabilityMetadata'

        then:
        tasks {
            succeeded ':collectReachabilityMetadata'
        }

        and:
        outputContains "[graalvm reachability metadata repository for org.graalvm.internal:library-with-reflection:1.5]: " +
                "Using metadata 2, which is not tested with any 1.x version, so the native image may fail at run time."
        outputDoesNotContain "Configuration directory not found. Trying latest version."
    }

    // Multi-project metadata collection must honor each project's configured repository URI. §FS-resources-and-metadata.3.
    def "subprojects can use different metadata repositories"() {
        given:
        settingsFile << """
rootProject.name = 'multi-project-native-config'
include 'first', 'second'
        """
        Files.createDirectories(path("first"))
        Files.createDirectories(path("second"))
        FileUtils.copyDirectory(new File("../samples/native-config-integration/config-directory").toPath(), path("first-repo"))
        FileUtils.copyDirectory(new File("../samples/native-config-integration/config-directory").toPath(), path("second-repo"))
        metadataConfig(path("first-repo")).text = metadataConfigFor("org.graalvm.internal.reflect.FirstProjectMessage")
        metadataConfig(path("second-repo")).text = metadataConfigFor("org.graalvm.internal.reflect.SecondProjectMessage")

        buildFile << """
plugins {
    id 'org.graalvm.buildtools.native' apply false
}

subprojects {
    apply plugin: 'java'
    apply plugin: 'org.graalvm.buildtools.native'

    dependencies {
        implementation("org.graalvm.internal:library-with-reflection:1.5")
    }
}

project(':first') {
    graalvmNative {
        metadataRepository {
            uri(rootProject.file("first-repo"))
        }
    }
}

project(':second') {
    graalvmNative {
        metadataRepository {
            uri(rootProject.file("second-repo"))
        }
    }
}
        """

        when:
        run ':first:collectReachabilityMetadata', ':second:collectReachabilityMetadata'

        then:
        tasks {
            succeeded ':first:collectReachabilityMetadata', ':second:collectReachabilityMetadata'
        }

        and: "each project copies metadata from its own configured repository"
        metadataOutput("first").text.contains("org.graalvm.internal.reflect.FirstProjectMessage")
        metadataOutput("second").text.contains("org.graalvm.internal.reflect.SecondProjectMessage")
    }

    private void moveRepositoryMetadataToMajorLine2() {
        def library = file("config-directory/org.graalvm.internal/library-with-reflection")
        assert new File(library, "1").renameTo(new File(library, "2"))
        new File(library, "index.json").text = '''[
  {
    "tested-versions": ["2.0"],
    "metadata-version": "2",
    "latest": true
  }
]'''
    }

    private static File metadataConfig(Path repository) {
        repository.resolve("org.graalvm.internal/library-with-reflection/1/reflect-config.json").toFile()
    }

    private List<String> nativeImageArgsFor(String taskName) {
        def matcher = result.output =~ /\[native-image-plugin\] Args are: \[@(.+?\.args), /
        assert matcher.find(): "Expected native-image argument file in output"
        Path workingDirectory = path("build", "native", taskName)
        Files.readAllLines(workingDirectory.resolve(matcher.group(1)).normalize())
    }

    private File metadataOutput(String projectName) {
        file(projectName, "build/native-reachability-metadata/META-INF/native-image/org.graalvm.internal/library-with-reflection/1.5/reflect-config.json")
    }

    private static String metadataConfigFor(String className) {
        """[
  {
    "name": "$className",
    "allDeclaredFields": true,
    "allDeclaredMethods": true
  }
]"""
    }

}
