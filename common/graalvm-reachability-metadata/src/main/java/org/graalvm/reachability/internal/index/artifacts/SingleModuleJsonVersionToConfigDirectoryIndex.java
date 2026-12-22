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
package org.graalvm.reachability.internal.index.artifacts;

import com.github.openjson.JSONArray;
import com.github.openjson.JSONObject;
import org.graalvm.reachability.DirectoryConfiguration;
import org.graalvm.reachability.internal.UncheckedIOException;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

public class SingleModuleJsonVersionToConfigDirectoryIndex implements VersionToConfigDirectoryIndex {
    private final Path moduleRoot;
    private final List<Artifact> artifacts;

    public SingleModuleJsonVersionToConfigDirectoryIndex(Path moduleRoot) {
        this.moduleRoot = moduleRoot;
        this.artifacts = parseIndexFile(moduleRoot);
    }

    private List<Artifact> parseIndexFile(Path rootPath) {
        Path indexFile = rootPath.resolve("index.json");
        try {
            String fileContent = Files.readString(indexFile);
            JSONArray json = new JSONArray(fileContent);
            List<Artifact> entries = new ArrayList<>();
            for (int i = 0; i < json.length(); i++) {
                entries.add(fromJson(json.getJSONObject(i)));
            }
            return entries;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

    }

    /**
     * Returns the configuration directory for the requested artifact.
     *
     * @param groupId the group ID of the artifact
     * @param artifactId the artifact ID of the artifact
     * @param version the version of the artifact
     * @return a configuration directory, or empty if no configuration directory is available
     */
    @Override
    public Optional<DirectoryConfiguration> findConfiguration(String groupId, String artifactId, String version) {
        Optional<DirectoryConfiguration> exactMatch = findConfigurationFor(groupId, artifactId, version, artifact -> artifact.getVersions().contains(version));
        return exactMatch.isPresent() ? exactMatch :
                findConfigurationFor(groupId, artifactId, version, artifact -> artifact.isDefaultFor(version));
    }

    @Override
    @Deprecated
    public Optional<DirectoryConfiguration> findLatestConfigurationFor(String groupId, String artifactId) {
        return findConfigurationFor(groupId, artifactId, null, Artifact::isLatest);
    }

    /**
     * Returns the matching configuration directory for the requested artifact.
     *
     * @param groupId the group ID of the artifact
     * @param artifactId the artifact ID of the artifact
     * @param version the version of the artifact
     * @return a configuration directory, or empty if no configuration directory is available
     */
    @Override
    public Optional<DirectoryConfiguration> findLatestConfigurationFor(String groupId, String artifactId, String version) {
        Optional<DirectoryConfiguration> defaultMatch = findConfigurationFor(groupId, artifactId, version, artifact -> artifact.isDefaultFor(version));
        return defaultMatch.isPresent() ? defaultMatch :
                findConfigurationFor(groupId, artifactId, version, Artifact::isLatest);
    }

    @Override
    public Optional<FallbackConfiguration> findFallbackConfigurationFor(String groupId, String artifactId, String version) {
        return findArtifact(artifact -> artifact.isDefaultFor(version))
                .or(() -> findArtifact(Artifact::isLatest).map(latest -> sameLineOrLatest(latest, version)))
                .map(artifact -> new FallbackConfiguration(toConfiguration(groupId, artifactId, version, artifact),
                        artifact.getDirectory(), artifact.uncoveredMajorLine(version).orElse(null)));
    }

    /** Keeps latest unless it crosses the version's major line. §FS-common-libraries.5.3.2. */
    private Artifact sameLineOrLatest(Artifact latest, String version) {
        if (latest.uncoveredMajorLine(version).isEmpty()) {
            return latest;
        }
        return closestTested(version, VersionLines::minor)
                .or(() -> closestTested(version, VersionLines::major))
                .orElse(latest);
    }

    /** Returns the entry that lists the tested version closest to the version on the same line. §FS-common-libraries.5.3.2. */
    private Optional<Artifact> closestTested(String version, Function<String, Optional<String>> line) {
        Optional<String> requestedLine = line.apply(version);
        if (requestedLine.isEmpty()) {
            return Optional.empty();
        }
        List<BigInteger> requested = VersionLines.leadingNumbers(version);
        Artifact closest = null;
        List<BigInteger> closestNumbers = null;
        for (Artifact artifact : artifacts) {
            if (artifact.getDirectory() == null) {
                continue;
            }
            for (String tested : artifact.getVersions()) {
                if (!line.apply(tested).equals(requestedLine)) {
                    continue;
                }
                List<BigInteger> numbers = VersionLines.leadingNumbers(tested);
                if (closest == null || VersionLines.isCloser(numbers, closestNumbers, requested)) {
                    closest = artifact;
                    closestNumbers = numbers;
                }
            }
        }
        return Optional.ofNullable(closest);
    }

    @Override
    public boolean isNotForNativeImage(String groupId, String artifactId, String version) {
        return artifacts.stream().anyMatch(artifact -> artifact.isNotForNativeImage(version));
    }

    private Optional<DirectoryConfiguration> findConfigurationFor(String groupId, String artifactId, String version,
            Predicate<? super Artifact> predicate) {
        return findArtifact(predicate).map(artifact -> toConfiguration(groupId, artifactId, version, artifact));
    }

    private Optional<Artifact> findArtifact(Predicate<? super Artifact> predicate) {
        return artifacts.stream().filter(predicate).findFirst();
    }

    private DirectoryConfiguration toConfiguration(String groupId, String artifactId, String version, Artifact artifact) {
        return new DirectoryConfiguration(groupId, artifactId, version, moduleRoot.resolve(artifact.getDirectory()),
                artifact.isOverride());
    }

    private Artifact fromJson(JSONObject json) {
        Set<String> testVersions = readTestedVersions(json.optJSONArray("tested-versions"));
        String directory = json.optString("metadata-version", null);
        boolean latest = json.optBoolean("latest");
        boolean override = json.optBoolean("override");
        String defaultFor = json.optString("default-for", null);
        boolean notForNativeImage = json.optBoolean("not-for-native-image");
        return new Artifact(testVersions, directory, latest, override, defaultFor, notForNativeImage);
    }

    private Set<String> readTestedVersions(JSONArray array) {
        Set<String> testVersions = new LinkedHashSet<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                testVersions.add(array.getString(i));
            }
        }
        return testVersions;
    }

}
