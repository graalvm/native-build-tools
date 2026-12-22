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

import java.util.Optional;

import org.graalvm.reachability.DirectoryConfiguration;

public interface VersionToConfigDirectoryIndex {

    /**
     * Returns the configuration for the requested artifact.
     * @param groupId the group ID of the artifact
     * @param artifactId the artifact ID of the artifact
     * @param version the version of the artifact
     * @return a configuration, or empty if no configuration directory is available
     */
    Optional<DirectoryConfiguration> findConfiguration(String groupId, String artifactId, String version);

    /**
     * Returns the latest configuration for the requested artifact.
     * @param groupId the group ID of the artifact
     * @param artifactId the artifact ID of the artifact
     * @return a configuration, or empty if no configuration directory is available
     * @deprecated in favor of {@link #findLatestConfigurationFor(String, String, String)}
     */
    @Deprecated
    Optional<DirectoryConfiguration> findLatestConfigurationFor(String groupId, String artifactId);

    /**
     * Returns the latest configuration for the requested artifact.
     * @param groupId the group ID of the artifact
     * @param artifactId the artifact ID of the artifact
     * @param version the version of the artifact
     * @return a configuration, or empty if no configuration directory is available
     */
    Optional<DirectoryConfiguration> findLatestConfigurationFor(String groupId, String artifactId, String version);

    /**
     * Selects the configuration for a version that no entry lists or matches, and reports whether it
     * comes from another release line. §FS-common-libraries.5.3.
     * @param groupId the group ID of the artifact
     * @param artifactId the artifact ID of the artifact
     * @param version the version of the artifact
     * @return the selected configuration, or empty if no configuration directory is available
     */
    Optional<FallbackConfiguration> findFallbackConfigurationFor(String groupId, String artifactId, String version);

    /**
     * Returns whether the artifact is marked as not applicable to native-image.
     *
     * @param groupId the group ID of the artifact
     * @param artifactId the artifact ID of the artifact
     * @param version the version of the artifact
     * @return true if the artifact is intentionally not covered by configuration files
     */
    default boolean isNotForNativeImage(String groupId, String artifactId, String version) {
        return false;
    }
}
