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

import com.sun.net.httpserver.HttpServer
import org.graalvm.buildtools.gradle.fixtures.AbstractFunctionalTest
import org.graalvm.buildtools.gradle.fixtures.FileUtils
import org.gradle.api.logging.LogLevel
import spock.lang.Issue
import spock.lang.Unroll

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NativeConfigRepoFunctionalTest extends AbstractFunctionalTest {
    private static final String FILLER_DIRECTORY = "0-filler"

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

    // Projects sharing a repository must wait for a complete extraction, never read one in progress. §FS-resources-and-metadata.3.
    @Issue("https://github.com/graalvm/native-build-tools/issues/1067")
    def "parallel projects can share a metadata repository which is not extracted yet"() {
        given: "an archive which takes a while to extract and only provides its metadata and schemas at the end"
        def archive = file("repo.zip")
        zipRepository(new File("../samples/native-config-integration/config-directory").toPath(), archive, 10_000)

        and: "a project which only starts collecting metadata once another one started extracting that archive"
        settingsFile << """
rootProject.name = 'parallel-native-config'
include 'first', 'second'
        """
        Files.createDirectories(path("first"))
        Files.createDirectories(path("second"))
        buildFile << """
import org.graalvm.buildtools.utils.FileUtils

plugins {
    id 'org.graalvm.buildtools.native' apply false
}

def archive = file("repo.zip")

subprojects {
    apply plugin: 'java'
    apply plugin: 'org.graalvm.buildtools.native'

    dependencies {
        implementation("org.graalvm.internal:library-with-reflection:1.5")
    }

    graalvmNative {
        metadataRepository {
            uri(archive)
        }
    }
}

// Waits in its own task, so that the collecting task doesn't hold on to the metadata service meanwhile
def cacheEntry = new File(gradle.gradleUserHomeDir, "native-build-tools/repositories/" + FileUtils.hashFor(archive.toURI()))
def awaitExtraction = tasks.register('awaitExtraction') {
    doLast {
        def deadline = System.nanoTime() + java.time.Duration.ofSeconds(60).toNanos()
        // The extraction directory is an implementation detail: look for the first archive entry at any plausible depth
        while (![cacheEntry, *(cacheEntry.listFiles() ?: [])].any { parent ->
            parent.listFiles()?.any { new File(it, "$FILLER_DIRECTORY").directory }
        }) {
            if (System.nanoTime() > deadline) {
                throw new GradleException("The extraction of the metadata repository didn't start")
            }
            Thread.sleep(1)
        }
    }
}

project(':second') {
    tasks.named('collectReachabilityMetadata') {
        dependsOn(awaitExtraction)
    }
}
        """

        when:
        run 'collectReachabilityMetadata', '--parallel', '--max-workers=4'

        then:
        tasks {
            succeeded ':first:collectReachabilityMetadata', ':second:collectReachabilityMetadata'
        }

        and: "each project gets the complete metadata"
        def expected = metadataConfig(new File("../samples/native-config-integration/config-directory").toPath()).text
        metadataOutput("first").text == expected
        metadataOutput("second").text == expected
    }

    // Whatever an interrupted build leaves in the cache must not be reused. §FS-resources-and-metadata.3.
    @Issue("https://github.com/graalvm/native-build-tools/issues/1067")
    def "ignores the leftovers of an interrupted metadata repository setup"() {
        given:
        def archive = file("repo.zip")
        zipRepository(new File("../samples/native-config-integration/config-directory").toPath(), archive, 0)
        settingsFile << "rootProject.name = 'interrupted-native-config'"
        buildFile << """
import org.graalvm.buildtools.utils.FileUtils

plugins {
    id 'java'
    id 'org.graalvm.buildtools.native'
}

dependencies {
    implementation("org.graalvm.internal:library-with-reflection:1.5")
}

def archive = file("repo.zip")

graalvmNative {
    metadataRepository {
        uri(archive)
    }
}

// Partial extractions, as left behind by plugin versions up to 1.1.22 and by later ones
def cacheEntry = new File(gradle.gradleUserHomeDir, "native-build-tools/repositories/" + FileUtils.hashFor(archive.toURI()))
['exploded', 'staging-1/repository'].each { new File(cacheEntry, it + '/org.graalvm.internal').mkdirs() }
        """

        when:
        run 'collectReachabilityMetadata'

        then:
        tasks {
            succeeded ':collectReachabilityMetadata'
        }
        file("build/native-reachability-metadata/META-INF/native-image/org.graalvm.internal/library-with-reflection/1.5/reflect-config.json").exists()
    }

    // An incomplete download must be repeated instead of being cached. §FS-resources-and-metadata.3.
    @Issue("https://github.com/graalvm/native-build-tools/issues/1067")
    @Unroll
    def "retries a truncated metadata repository download when the server #label its size"() {
        given: "a server which ends its first response halfway through the archive"
        def archive = file("repo.zip")
        zipRepository(new File("../samples/native-config-integration/config-directory").toPath(), archive, 0)
        def requests = new AtomicInteger()
        def server = HttpServer.create(new InetSocketAddress(InetAddress.loopbackAddress, 0), 0)
        server.createContext("/repo.zip") { exchange ->
            byte[] content = archive.bytes
            int length = requests.incrementAndGet() == 1 ? content.length.intdiv(2) : content.length
            // A length of 0 selects a chunked response, which doesn't tell the client how much to expect
            exchange.sendResponseHeaders(200, announcesSize ? content.length : 0)
            exchange.responseBody.write(content, 0, length)
            exchange.close()
        }
        server.start()

        and:
        settingsFile << "rootProject.name = 'truncated-native-config'"
        buildFile << """
plugins {
    id 'java'
    id 'org.graalvm.buildtools.native'
}

dependencies {
    implementation("org.graalvm.internal:library-with-reflection:1.5")
}

graalvmNative {
    metadataRepository {
        uri("http://localhost:${server.address.port}/repo.zip")
    }
}
        """

        when:
        run 'collectReachabilityMetadata'

        then:
        tasks {
            succeeded ':collectReachabilityMetadata'
        }
        requests.get() == 2

        cleanup:
        server?.stop(0)

        where:
        announcesSize | label
        true          | "announces"
        false         | "doesn't announce"
    }

    private static File metadataConfig(Path repository) {
        repository.resolve("org.graalvm.internal/library-with-reflection/1/reflect-config.json").toFile()
    }

    // A TAR archive which ends between two files extracts without any error. §FS-resources-and-metadata.3.
    @Issue("https://github.com/graalvm/native-build-tools/issues/1067")
    def "retries a metadata repository download which is truncated between two files of a TAR archive"() {
        given: "an archive of two gzip members, the second one providing the metadata"
        def repository = new File("../samples/native-config-integration/config-directory").toPath()
        def metadata = metadataConfig(repository).toPath()
        List<Path> others = Files.walk(repository).withCloseable { files ->
            files.filter { Files.isRegularFile(it) && it != metadata }.sorted().toList()
        }
        byte[] firstMember = gzip(others.collect { tarEntry(repository, it) } as byte[][])
        byte[] secondMember = gzip(tarEntry(repository, metadata), new byte[1024])

        and: "a server which ends its first response after the first member, without announcing a size"
        def requests = new AtomicInteger()
        def server = HttpServer.create(new InetSocketAddress(InetAddress.loopbackAddress, 0), 0)
        server.createContext("/repo.tar.gz") { exchange ->
            boolean complete = requests.incrementAndGet() > 1
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.write(firstMember)
            if (complete) {
                exchange.responseBody.write(secondMember)
            }
            exchange.close()
        }
        server.start()

        and:
        settingsFile << "rootProject.name = 'truncated-tar-native-config'"
        buildFile << """
plugins {
    id 'java'
    id 'org.graalvm.buildtools.native'
}

dependencies {
    implementation("org.graalvm.internal:library-with-reflection:1.5")
}

graalvmNative {
    metadataRepository {
        uri("http://localhost:${server.address.port}/repo.tar.gz")
    }
}
        """

        when:
        run 'collectReachabilityMetadata'

        then:
        tasks {
            succeeded ':collectReachabilityMetadata'
        }
        requests.get() == 2
        file("build/native-reachability-metadata/META-INF/native-image/org.graalvm.internal/library-with-reflection/1.5/reflect-config.json").text == metadata.toFile().text

        cleanup:
        server?.stop(0)
    }

    // A rejected repository must not stay in the cache. §FS-resources-and-metadata.3.
    @Issue("https://github.com/graalvm/native-build-tools/issues/1067")
    @Unroll
    def "uses a metadata repository archive which replaces #label"() {
        given:
        def repository = new File("../samples/native-config-integration/config-directory").toPath()
        def archive = file("repo.zip")
        if (empty) {
            new ZipOutputStream(archive.newOutputStream()).close()
        } else {
            zipRepository(repository.resolve("org.graalvm.internal"), archive, 0)
        }
        settingsFile << "rootProject.name = 'replaced-native-config'"
        buildFile << """
plugins {
    id 'java'
    id 'org.graalvm.buildtools.native'
}

dependencies {
    implementation("org.graalvm.internal:library-with-reflection:1.5")
}

graalvmNative {
    metadataRepository {
        uri(file("repo.zip"))
    }
}
        """

        when:
        fails 'collectReachabilityMetadata'

        then: "the error names the archive instead of a temporary directory"
        // Gradle resolves aliases of the temporary directory, which macOS and Windows use
        def archiveUri = archive.toPath().toRealPath().toFile().toURI()
        errorOutputContains("The configured GraalVM reachability metadata repository at ${archiveUri} does not contain a 'schemas' directory")

        when:
        zipRepository(repository, archive, 0)
        run 'collectReachabilityMetadata'

        then:
        tasks {
            succeeded ':collectReachabilityMetadata'
        }
        file("build/native-reachability-metadata/META-INF/native-image/org.graalvm.internal/library-with-reflection/1.5/reflect-config.json").exists()

        where:
        label                      | empty
        "an empty one"             | true
        "one which has no schemas" | false
    }

    /**
     * Creates a regular file entry of a TAR archive: a header block, then the contents padded to full blocks.
     */
    private static byte[] tarEntry(Path repository, Path file) {
        byte[] content = Files.readAllBytes(file)
        def entry = new byte[512 + content.length + Math.floorMod(-content.length, 512)]
        def put = { int offset, String value -> System.arraycopy(value.bytes, 0, entry, offset, value.length()) }
        put(0, repository.relativize(file).toString().replace(File.separator, "/"))
        put(100, "0000644")
        put(108, "0000000")
        put(116, "0000000")
        put(124, String.format("%011o", content.length))
        put(136, "00000000000")
        put(148, " " * 8)
        put(156, "0")
        put(257, "ustar")
        put(263, "00")
        int checksum = (0..<512).sum { entry[it] & 0xff } as int
        put(148, String.format("%06o", checksum) + "\0 ")
        System.arraycopy(content, 0, entry, 512, content.length)
        entry
    }

    private static byte[] gzip(byte[]... contents) {
        def out = new ByteArrayOutputStream()
        new GZIPOutputStream(out).withCloseable { gzip -> contents.each { gzip.write(it) } }
        out.toByteArray()
    }

    /**
     * Zips a repository after many small files, which Gradle extracts first because it visits archives in alphabetical order.
     */
    private static void zipRepository(Path repository, File archive, int fillerCount) {
        new ZipOutputStream(archive.newOutputStream()).withCloseable { zip ->
            fillerCount.times {
                zip.putNextEntry(new ZipEntry("$FILLER_DIRECTORY/${it}.json"))
                zip << "{}"
                zip.closeEntry()
            }
            Files.walk(repository).withCloseable { files ->
                files.filter { Files.isRegularFile(it) }.sorted().forEach {
                    zip.putNextEntry(new ZipEntry(repository.relativize(it).toString().replace(File.separator, "/")))
                    zip << Files.readAllBytes(it)
                    zip.closeEntry()
                }
            }
        }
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
