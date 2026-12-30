/*
 * Copyright (c) 2020, 2022, Oracle and/or its affiliates. All rights reserved.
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

package org.graalvm.buildtools.maven;

import org.apache.maven.artifact.Artifact;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.BuildPluginManager;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.logging.Logger;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResolutionException;
import org.eclipse.aether.resolution.DependencyResult;
import org.graalvm.buildtools.VersionInfo;
import org.graalvm.buildtools.maven.config.MetadataRepositoryConfiguration;
import org.graalvm.buildtools.utils.ExponentialBackoff;
import org.graalvm.buildtools.utils.FileUtils;
import org.graalvm.buildtools.utils.NativeImageConfigurationUtils;
import org.graalvm.reachability.DirectoryConfiguration;
import org.graalvm.reachability.GraalVMReachabilityMetadataRepository;
import org.graalvm.reachability.internal.FileSystemRepository;

import javax.inject.Inject;
import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.graalvm.buildtools.utils.SharedConstants.METADATA_REPO_URL_TEMPLATE;

/**
 * @author Sebastien Deleuze
 */
public abstract class AbstractNativeMojo extends AbstractSkippableMojo {
    private static final String GROUP_ID = "org.graalvm.buildtools";
    private static final String GRAALVM_REACHABILITY_METADATA_ARTIFACT_ID = "graalvm-reachability-metadata";
    private static final String REPOSITORY_FORMAT = "zip";

    @Parameter(defaultValue = "${plugin}", readonly = true) // Maven 3 only
    protected PluginDescriptor plugin;

    @Parameter(defaultValue = "${session}", readonly = true)
    protected MavenSession session;

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    protected MavenProject project;

    /**
     * Under normal circumstances the native-image executable will be located using the available environment.
     * In some cases it is desirable to override the location of the native-image executable.
     * One usecase is to start the native-image executable in a docker environment instead of being locally installed.
     */
    @Parameter(property = "nativeImageExecutable")
    protected Path nativeImageExecutable;

    @Parameter(defaultValue = "${project.build.directory}/graalvm-reachability-metadata", required = true)
    protected File reachabilityMetadataOutputDirectory;

    @Parameter(alias = "metadataRepository")
    protected MetadataRepositoryConfiguration metadataRepositoryConfiguration;

    @Parameter(defaultValue = "3")
    protected int metadataRepositoryMaxRetries;

    @Parameter(defaultValue = "100")
    protected int metadataRepositoryInitialBackoffMillis;

    protected final Set<DirectoryConfiguration> metadataRepositoryConfigurations;

    protected GraalVMReachabilityMetadataRepository metadataRepository;

    @Component
    protected Logger logger;

    @Component
    protected MavenSession mavenSession;

    @Component
    protected MavenProject mavenProject;

    @Component
    protected BuildPluginManager pluginManager;

    @Component
    protected RepositorySystem repositorySystem;

    @Inject
    protected AbstractNativeMojo() {
        metadataRepositoryConfigurations = new HashSet<>();
    }

    @Override
    protected void initialize() throws MojoExecutionException, MojoFailureException {
        super.initialize();
        if (nativeImageExecutable != null) {
            NativeImageConfigurationUtils.overrideNativeImage(nativeImageExecutable);
        }
    }

    protected boolean isMetadataRepositoryEnabled() {
        return metadataRepositoryConfiguration == null || metadataRepositoryConfiguration.isEnabled();
    }

    protected void configureMetadataRepository() {
        if (!isMetadataRepositoryEnabled()) {
            logger.warn("GraalVM reachability metadata repository is disabled");
            return;
        }

        Path destinationRoot = reachabilityMetadataOutputDirectory.toPath();
        if (Files.exists(destinationRoot) && !Files.isDirectory(destinationRoot)) {
            throw new RuntimeException("Metadata repository must be a directory, please remove regular file at: " + destinationRoot);
        }
        try {
            Files.createDirectories(destinationRoot);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        Path repoPath = metadataRepositoryConfiguration != null ? getRepo(destinationRoot) : getDefaultRepo(destinationRoot);
        if (repoPath == null) {
            throw new RuntimeException("Cannot pull GraalVM reachability metadata repository either from the one specified in the configuration or the default one.\n" +
                    "Note: Since the repository is enabled by default, you can disable it manually in your pom.xml file (see this: " +
                    "https://graalvm.github.io/native-build-tools/latest/maven-plugin.html#_configuring_the_metadata_repository)");
        } else {
            logSelectedMetadataRepository();
            metadataRepository = new FileSystemRepository(repoPath, new FileSystemRepository.Logger() {
                @Override
                public void log(String groupId, String artifactId, String version, Supplier<String> message) {
                    logger.info(String.format("[graalvm reachability metadata repository for %s:%s:%s]: %s", groupId, artifactId, version, message.get()));
                }
            });
        }
    }

    private void logSelectedMetadataRepository() {
        // Normal Maven output exposes the repository selection. §FS-resources-and-metadata.2.
        logger.info("Using GraalVM reachability metadata repository " + describeSelectedMetadataRepository());
    }

    private String describeSelectedMetadataRepository() {
        if (metadataRepositoryConfiguration != null) {
            if (metadataRepositoryConfiguration.getVersion() != null) {
                return "version " + metadataRepositoryConfiguration.getVersion();
            }
            if (metadataRepositoryConfiguration.getLocalPath() != null) {
                return "from " + metadataRepositoryConfiguration.getLocalPath().toURI().toASCIIString();
            }
            if (metadataRepositoryConfiguration.getUrl() != null) {
                return "from " + metadataRepositoryConfiguration.getUrl();
            }
        }
        return "version " + VersionInfo.METADATA_REPO_VERSION;
    }

    private Path getDefaultRepo(Path destinationRoot) {
        // Prefer the default metadata repository artifact when the user did not pin a source. §FS-resources-and-metadata.2.
        URL targetUrl = resolveDefaultMetadataRepositoryUrl();
        if (targetUrl == null) {
            logger.warn("Unable to find the GraalVM reachability metadata repository in Maven repository. " +
                    "Falling back to the default repository.");
            String metadataUrl = String.format(METADATA_REPO_URL_TEMPLATE, VersionInfo.METADATA_REPO_VERSION);
            try {
                targetUrl = new URI(metadataUrl).toURL();
            } catch (URISyntaxException | MalformedURLException e) {
                throw new RuntimeException(e);
            }
        }

        return downloadMetadataRepo(destinationRoot, targetUrl);
    }

    private Path getRepo(Path destinationRoot) {
        if (metadataRepositoryConfiguration.getLocalPath() != null) {
            Path localPath = metadataRepositoryConfiguration.getLocalPath().toPath();
            Path destination = destinationRoot.resolve(FileUtils.hashFor(localPath.toUri()));
            return unzipLocalMetadata(localPath, destination);
        } else {
            URL targetUrl = metadataRepositoryConfiguration.getUrl();
            if (targetUrl == null) {
                String version = metadataRepositoryConfiguration.getVersion();
                if (version == null) {
                    // Both the URL and version are unset, so we want to use
                    // the version from Maven Central. §FS-resources-and-metadata.2.
                    targetUrl = resolveDefaultMetadataRepositoryUrl();
                    if (targetUrl == null) {
                        logger.warn("Unable to find the GraalVM reachability metadata repository in Maven repository. " +
                                "Falling back to the default repository.");
                        version = VersionInfo.METADATA_REPO_VERSION;
                    }
                }
                if (version != null) {
                    String metadataUrl = String.format(METADATA_REPO_URL_TEMPLATE, version);
                    try {
                        targetUrl = new URI(metadataUrl).toURL();
                    } catch (URISyntaxException | MalformedURLException e) {
                        throw new RuntimeException(e);
                    }
                }
            }

            URL finalTargetUrl = targetUrl;
            return ExponentialBackoff.get()
                .withMaxRetries(metadataRepositoryMaxRetries)
                .withInitialWaitPeriod(Duration.ofMillis(metadataRepositoryInitialBackoffMillis))
                .supply(() -> downloadMetadataRepo(destinationRoot, finalTargetUrl));
        }
    }

    private Path downloadMetadataRepo(Path destinationRoot, URL targetUrl) {
        Path destination;
        try {
            destination = destinationRoot.resolve(FileUtils.hashFor(targetUrl.toURI()));
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
        if (Files.exists(destination)) {
            return destination;
        } else {
            Optional<Path> download = downloadMetadata(targetUrl, destination);
            if (download.isPresent()) {
                logger.info("Downloaded GraalVM reachability metadata repository from " + targetUrl);
                return unzipLocalMetadata(download.get(), destination);
            }
        }

        return null;
    }

    /**
     * Downloads the metadata repository from Maven Central and returns the path to the downloaded file.
     * @return the path to the downloaded repository file, or null if not found
     */
    protected URL resolveDefaultMetadataRepositoryUrl() {
        RepositorySystemSession repositorySession = mavenSession.getRepositorySession();
        CollectRequest collectRequest = new CollectRequest();
        collectRequest.setRepositories(project.getRemoteProjectRepositories());
        Dependency repository = new Dependency(new DefaultArtifact(
                GROUP_ID,
                GRAALVM_REACHABILITY_METADATA_ARTIFACT_ID,
                "repository",
                REPOSITORY_FORMAT,
                VersionInfo.NBT_VERSION
        ), "runtime");
        collectRequest.addDependency(
                repository
        );
        DependencyRequest dependencyRequest = new DependencyRequest(collectRequest, null);

        DependencyResult dependencyResult = null;
        try {
            dependencyResult = repositorySystem.resolveDependencies(repositorySession, dependencyRequest);
        } catch (DependencyResolutionException e) {
            return null;
        }
        return dependencyResult.getArtifactResults()
                .stream()
                .filter(result -> result.getArtifact().getGroupId().equals(GROUP_ID) &&
                        result.getArtifact().getArtifactId().equals(GRAALVM_REACHABILITY_METADATA_ARTIFACT_ID)
                ).findFirst()
                .map(r -> {
                    try {
                        return r.getArtifact().getFile().toURI().toURL();
                    } catch (MalformedURLException e) {
                        return null;
                    }
                })
                .orElse(null);
    }

    protected String describeMetadataRepositoryLocation() {
        if (metadataRepositoryConfiguration != null) {
            if (metadataRepositoryConfiguration.getLocalPath() != null) {
                return metadataRepositoryConfiguration.getLocalPath().toURI().toASCIIString();
            }
            if (metadataRepositoryConfiguration.getUrl() != null) {
                return metadataRepositoryConfiguration.getUrl().toString();
            }
            if (metadataRepositoryConfiguration.getVersion() != null) {
                return String.format(METADATA_REPO_URL_TEMPLATE, metadataRepositoryConfiguration.getVersion());
            }
        }
        URL resolved = resolveDefaultMetadataRepositoryUrl();
        if (resolved != null) {
            return resolved.toString();
        }
        return String.format(METADATA_REPO_URL_TEMPLATE, VersionInfo.METADATA_REPO_VERSION);
    }

    public boolean isArtifactExcludedFromMetadataRepository(Artifact dependency) {
        return isModuleExcludedFromMetadataRepository(dependency.getGroupId(), dependency.getArtifactId());
    }

    private boolean isModuleExcludedFromMetadataRepository(String groupId, String artifactId) {
        if (metadataRepositoryConfiguration == null || metadataRepositoryConfiguration.getDependencies() == null) {
            return false;
        }
        return metadataRepositoryConfiguration.getDependencies().stream()
                .filter(MetadataRepositoryConfiguration.DependencyConfiguration::isExcluded)
                .anyMatch(dependency -> dependency.getGroupId().equals(groupId) && dependency.getArtifactId().equals(artifactId));
    }

    protected void maybeAddDependencyMetadata(Artifact dependency, Consumer<File> excludeAction) {
        addDependencyMetadata(Collections.singleton(dependency), excludeAction);
    }

    /** Resolves all eligible Maven dependencies as one graph-aware repository query.
     * §common/FS-common-libraries.5.1 §FS-resources-and-metadata.2. */
    protected void addDependencyMetadata(Collection<Artifact> dependencies, Consumer<File> excludeAction) {
        if (isMetadataRepositoryEnabled() && metadataRepository != null) {
            List<Artifact> eligibleDependencies = dependencies.stream()
                    .filter(dependency -> !isArtifactExcludedFromMetadataRepository(dependency))
                    .collect(java.util.stream.Collectors.toList());
            Set<DirectoryConfiguration> configurations = metadataRepository.findConfigurationsFor(q -> {
                q.useLatestConfigWhenVersionIsUntested();
                for (Artifact dependency : eligibleDependencies) {
                    q.forArtifact(artifact -> {
                        artifact.gav(String.join(":",
                                dependency.getGroupId(),
                                dependency.getArtifactId(),
                                dependency.getVersion()));
                        getMetadataVersion(dependency).ifPresent(artifact::forceConfigVersion);
                    });
                }
            });
            Set<DirectoryConfiguration> eligibleConfigurations = configurations.stream()
                    .filter(configuration -> !isModuleExcludedFromMetadataRepository(
                            configuration.getGroupId(), configuration.getArtifactId()))
                    .collect(java.util.stream.Collectors.toSet());
            metadataRepositoryConfigurations.addAll(eligibleConfigurations);
            if (excludeAction != null) {
                Map<String, Artifact> dependenciesByCoordinates = new LinkedHashMap<>();
                for (Artifact dependency : eligibleDependencies) {
                    dependenciesByCoordinates.put(dependency.getGroupId() + ":" + dependency.getArtifactId(), dependency);
                }
                eligibleConfigurations.stream()
                        .filter(DirectoryConfiguration::isOverride)
                        .map(configuration -> dependenciesByCoordinates.get(
                                configuration.getGroupId() + ":" + configuration.getArtifactId()))
                        .filter(java.util.Objects::nonNull)
                        .map(Artifact::getFile)
                        .filter(java.util.Objects::nonNull)
                        .forEach(excludeAction);
            }
        }
    }

    protected Optional<String> getMetadataVersion(Artifact dependency) {
        if (metadataRepositoryConfiguration == null) {
            return Optional.empty();
        } else {
            return metadataRepositoryConfiguration.getMetadataVersion(dependency);
        }
    }

    protected Optional<Path> downloadMetadata(URL url, Path destination) {
        return FileUtils.download(url, destination, logger::error);
    }

    protected Path unzipLocalMetadata(Path localPath, Path destination) {
        if (Files.exists(localPath)) {
            if (FileUtils.isZip(localPath)) {
                if (!Files.exists(destination) && !destination.toFile().mkdirs()) {
                    throw new RuntimeException("Failed creating destination directory");
                }
                FileUtils.extract(localPath, destination, logger::error);
                return destination;
            } else if (Files.isDirectory(localPath)) {
                return localPath;
            } else {
                logger.warn("Unable to extract metadata repository from " + localPath + ". " +
                        "It needs to be either a ZIP file or an exploded directory");
            }
        } else {
            logger.error("GraalVM reachability metadata repository path does not exist: " + localPath);
        }
        return null;
    }
}
