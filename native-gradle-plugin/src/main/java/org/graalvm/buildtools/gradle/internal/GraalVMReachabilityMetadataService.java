/*
 * Copyright (c) 2020, 2022 Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.buildtools.gradle.internal;

import org.graalvm.buildtools.utils.ExponentialBackoff;
import org.graalvm.buildtools.utils.FileUtils;
import org.graalvm.buildtools.utils.SchemaValidationUtils;
import org.graalvm.reachability.DirectoryConfiguration;
import org.graalvm.reachability.GraalVMReachabilityMetadataRepository;
import org.graalvm.reachability.Query;
import org.graalvm.reachability.internal.FileSystemRepository;
import org.gradle.api.artifacts.ModuleVersionIdentifier;
import org.gradle.api.file.ArchiveOperations;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.logging.LogLevel;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.api.provider.Property;
import org.gradle.api.resources.ReadableResource;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

import javax.inject.Inject;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

public abstract class GraalVMReachabilityMetadataService implements BuildService<GraalVMReachabilityMetadataService.Params>, GraalVMReachabilityMetadataRepository {
    private static final Logger LOGGER = Logging.getLogger(GraalVMReachabilityMetadataService.class);
    private static final int TAR_END_MARKER_SIZE = 2 * 512;

    private final GraalVMReachabilityMetadataRepository repository;

    @Inject
    protected abstract ArchiveOperations getArchiveOperations();

    @Inject
    protected abstract FileSystemOperations getFileOperations();

    public interface Params extends BuildServiceParameters {
        Property<Integer> getBackoffMaxRetries();

        Property<Boolean> getEnabled();

        Property<Integer> getInitialBackoffMillis();

        Property<LogLevel> getLogLevel();

        Property<URI> getUri();

        Property<String> getRepositoryDescription();

        DirectoryProperty getCacheDir();
    }

    public GraalVMReachabilityMetadataService() throws URISyntaxException {
        URI uri = getParameters().getUri().get();
        this.repository = newRepository(uri);
        if (getParameters().getEnabled().get()) {
            // Normal Gradle output exposes the enabled repository selection. §FS-resources-and-metadata.3.
            GraalVMLogger.of(LOGGER).lifecycle("Using GraalVM reachability metadata repository " + getParameters().getRepositoryDescription().get());
        }
    }

    private GraalVMReachabilityMetadataRepository newRepository(URI uri) throws URISyntaxException {
        String cacheKey = FileUtils.hashFor(uri);
        String path = uri.getPath();
        LogLevel logLevel = getParameters().getLogLevel().get();
        if (uri.getScheme().equals("file")) {
            File localFile = new File(uri);
            if (FileSystemRepository.isSupportedArchiveFormat(path)) {
                return newRepositoryFromCache(uri, cacheKey, stagingDir -> extract(localFile, stagingDir.resolve("repository")), logLevel);
            }
            return newRepositoryFromDirectory(localFile.toPath(), logLevel);
        }
        String format = FileSystemRepository.getArchiveFormat(path);
        if (format != null) {
            ExponentialBackoff backoff = ExponentialBackoff.get()
                .withMaxRetries(getParameters().getBackoffMaxRetries().get())
                .withInitialWaitPeriod(Duration.ofMillis(getParameters().getInitialBackoffMillis().get()));
            // The archive isn't cached: one which can't be extracted has to be downloaded again. §FS-resources-and-metadata.3.
            return newRepositoryFromCache(uri, cacheKey, stagingDir -> backoff.supply(() -> {
                Path attemptDir = Files.createTempDirectory(stagingDir, "attempt-");
                Path archive = attemptDir.resolve("archive" + format);
                download(uri, archive);
                return extract(archive.toFile(), attemptDir.resolve("repository"));
            }), logLevel);
        }
        throw new UnsupportedOperationException("Remote URI must point to a zip, a tar.gz or tar.bz2 file");
    }

    private FileSystemRepository newRepositoryFromCache(URI uri, String cacheKey, AtomicCacheEntry.Producer producer, LogLevel logLevel) {
        Path entry = getParameters().getCacheDir().dir(cacheKey).get().getAsFile().toPath().resolve("repository");
        Path repositoryDir = AtomicCacheEntry.getOrCreate(entry, stagingDir -> {
            Path produced = producer.produce(stagingDir);
            // A rejected repository must not be cached: its archive may be fixed later. §FS-resources-and-metadata.3.
            SchemaValidationUtils.validateSchemas(produced, uri.toString());
            return produced;
        }, dir -> getFileOperations().delete(spec -> spec.delete(dir)));
        return newRepositoryFromDirectory(repositoryDir, logLevel);
    }

    private Path extract(File archive, Path target) throws IOException {
        LOGGER.info("Extracting {} to {}", archive, target);
        if (!archive.getName().endsWith(".zip")) {
            checkTarIsComplete(archive);
        }
        Files.createDirectory(target);
        getFileOperations().copy(spec -> {
            if (archive.getName().endsWith(".zip")) {
                spec.from(getArchiveOperations().zipTree(archive));
            } else if (archive.getName().endsWith(".tar.gz")) {
                spec.from(getArchiveOperations().tarTree(archive));
            } else if (archive.getName().endsWith(".tar.bz2")) {
                spec.from(getArchiveOperations().tarTree(archive));
            }
            spec.into(target);
        });
        return target;
    }

    /**
     * Extracting a TAR archive which ends between two of its files doesn't fail, but misses the remaining files.
     * Complete archives end with at least two blocks of zeros. §FS-resources-and-metadata.3.
     */
    private void checkTarIsComplete(File archive) throws IOException {
        ReadableResource tar = archive.getName().endsWith(".tar.gz")
            ? getArchiveOperations().gzip(archive)
            : getArchiveOperations().bzip2(archive);
        long trailingZeros = 0;
        try (InputStream inputStream = tar.read()) {
            byte[] buffer = new byte[8192];
            int length;
            while ((length = inputStream.read(buffer)) != -1) {
                for (int i = 0; i < length; i++) {
                    trailingZeros = buffer[i] == 0 ? trailingZeros + 1 : 0;
                }
            }
        }
        if (trailingZeros < TAR_END_MARKER_SIZE) {
            throw new IOException("Incomplete archive " + archive + ": the end of the TAR archive is missing");
        }
    }

    private static void download(URI uri, Path target) throws IOException {
        URLConnection connection = uri.toURL().openConnection();
        long expectedSize = connection.getContentLengthLong();
        long actualSize;
        try (InputStream inputStream = connection.getInputStream()) {
            actualSize = Files.copy(inputStream, target);
        }
        // A connection closed early looks like a regular end of stream. §FS-resources-and-metadata.3.
        if (expectedSize >= 0 && actualSize != expectedSize) {
            throw new IOException("Incomplete download of " + uri + ": expected " + expectedSize + " bytes but got " + actualSize);
        }
    }

    private FileSystemRepository newRepositoryFromDirectory(Path path, LogLevel logLevel) {
        if (Files.isDirectory(path)) {
            return new FileSystemRepository(path, new FileSystemRepository.Logger() {
                @Override
                public void log(String groupId, String artifactId, String version, Supplier<String> message) {
                    LOGGER.log(logLevel, "[graalvm reachability metadata repository for {}:{}:{}]: {}", groupId, artifactId, version, message.get());
                }
            });
        } else {
            throw new IllegalArgumentException("GraalVM reachability metadata repository URI must point to a directory");
        }
    }

    /**
     * Performs a generic query on the repository, returning a list of
     * configurations. The query may be parameterized with
     * a number of artifacts, and can be used to refine behavior, for
     * example if a configuration directory isn't available for a
     * particular artifact version.
     *
     * @param queryBuilder the query builder
     * @return the set of configurations matching the query
     */
    @Override
    public Set<DirectoryConfiguration> findConfigurationsFor(Consumer<? super Query> queryBuilder) {
        return repository.findConfigurationsFor(queryBuilder);
    }

    @Override
    public boolean isCoveredByRepository(Consumer<? super Query> queryBuilder) {
        return repository.isCoveredByRepository(queryBuilder);
    }

    /**
     * Returns a list of configuration directories for the specified artifact.
     * There may be more than one configuration directory for a given artifact,
     * but the list may also be empty if the repository doesn't contain any.
     * Never null.
     *
     * @param gavCoordinates the artifact GAV coordinates (group:artifact:version)
     * @return a list of configurations
     */
    @Override
    public Set<DirectoryConfiguration> findConfigurationsFor(String gavCoordinates) {
        return repository.findConfigurationsFor(gavCoordinates);
    }

    /**
     * Returns the set of configuration directories for all the modules supplied
     * as an argument.
     *
     * @param modules the list of modules
     * @return the set of configurations
     */
    @Override
    public Set<DirectoryConfiguration> findConfigurationsFor(Collection<String> modules) {
        return repository.findConfigurationsFor(modules);
    }

    public Set<DirectoryConfiguration> findConfigurationsFor(Set<String> excludedModules, Map<String, String> forcedVersions, ModuleVersionIdentifier moduleVersion) {
        return findConfigurationsForModules(excludedModules, forcedVersions, List.of(moduleVersion));
    }

    /** Selects metadata from the complete eligible resolved graph. §common/FS-common-libraries.5.1 §FS-resources-and-metadata.3. */
    public Set<DirectoryConfiguration> findConfigurationsForModules(Set<String> excludedModules,
            Map<String, String> forcedVersions, Collection<? extends ModuleVersionIdentifier> moduleVersions) {
        Set<DirectoryConfiguration> configurations = findConfigurationsFor(query -> {
            for (ModuleVersionIdentifier moduleVersion : moduleVersions) {
                Objects.requireNonNull(moduleVersion);
                String groupAndArtifact = moduleVersion.getGroup() + ":" + moduleVersion.getName();
                if (!excludedModules.contains(groupAndArtifact)) {
                    query.forArtifact(artifact -> {
                        artifact.gav(groupAndArtifact + ":" + moduleVersion.getVersion());
                        if (forcedVersions.containsKey(groupAndArtifact)) {
                            artifact.forceConfigVersion(forcedVersions.get(groupAndArtifact));
                        }
                    });
                }
            }
            query.useLatestConfigWhenVersionIsUntested();
        });
        Set<DirectoryConfiguration> eligibleConfigurations = new LinkedHashSet<>();
        for (DirectoryConfiguration configuration : configurations) {
            if (!excludedModules.contains(configuration.getGroupId() + ":" + configuration.getArtifactId())) {
                eligibleConfigurations.add(configuration);
            }
        }
        return eligibleConfigurations;
    }

    public Optional<Path> getRepositoryDirectory() {
        if (repository instanceof FileSystemRepository fsRepo) {
            return Optional.of(fsRepo.getRootDirectory());
        }
        return Optional.empty();
    }
}
