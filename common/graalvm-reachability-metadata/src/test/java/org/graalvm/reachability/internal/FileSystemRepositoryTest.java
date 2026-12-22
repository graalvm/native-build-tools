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

package org.graalvm.reachability.internal;

import org.graalvm.reachability.DirectoryConfiguration;
import org.graalvm.reachability.Query;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Protects reachability metadata version selection and query results. §FS-common-libraries.5.1.
class FileSystemRepositoryTest {
    private FileSystemRepository repository;
    private Path repoPath;
    private Result result;
    private RecordingLogger logger;

    @Test
    void testRepo1() {
        // when:
        withRepo("repo1");
        lookup("org:foo:1.0");

        // then:
        result.hasSinglePath("org/foo/1.0");
        result.hasNoOverride();

        // when:
        lookup("org:foo:1.1");
        result.hasOverride();

        // then:
        result.hasSinglePath("org/foo/1.1");

        // when:
        lookup("org:foo:1.2");

        // then:
        result.isEmpty();
    }

    @Test
    void testRepo2() {
        // when:
        withRepo("repo2");
        lookup("org:foo:1.1");

        // then:
        result.hasSinglePath("org/foo/1.1");
        result.hasNoOverride();
    }

    @Test
    void canDefaultToLatestConfigDir() {
        // when:
        withRepo("repo1");
        lookup(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifacts("org:foo:1.2");
        });

        // then:
        result.hasSinglePath("org/foo/1.1");

        //when: "order of spec shouldn't matter"
        lookup(q -> {
            q.forArtifacts("org:foo:1.2");
            q.useLatestConfigWhenVersionIsUntested();
        });

        // then:
        result.hasSinglePath("org/foo/1.1");
    }

    @Test
    void canForceToParticularConfigVersion() {
        // when:
        withRepo("repo1");

        lookup(q -> q.forArtifact(artifact -> {
            artifact.gav("org:foo:1.2");
            artifact.forceConfigVersion("1.0");
        }));

        // then:
        result.hasSinglePath("org/foo/1.0");
    }

    @Test
    void forcingToNonExistentDirectoryReturnsEmpty() {
        // when:
        withRepo("repo1");

        lookup(q -> q.forArtifact(artifact -> {
            artifact.gav("org:foo:1.2");
            artifact.forceConfigVersion("123");
        }));

        // then:
        result.isEmpty();
    }

    @Test
    void canUseLatestConfigDir() {
        // when:
        withRepo("repo1");
        lookup(q -> q.forArtifact(artifact -> {
            artifact.gav("org:foo:1.2");
            artifact.useLatestConfigWhenVersionIsUntested();
        }));

        // then:
        result.hasSinglePath("org/foo/1.1");

        // when:
        lookup(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifact(artifact -> {
                artifact.gav("org:foo:1.2");
                // Can override default global
                artifact.doNotUseLatestConfigWhenVersionIsUntested();
            });
        });

        // then:
        result.isEmpty();
    }

    @Test
    void notForNativeImageIndexCoversArtifactWithoutConfigurationFiles() {
        // when:
        withRepo("repo-not-for-native-image");

        // then:
        assertTrue(repository.isCoveredByRepository("com.foo:native-only:1.0"));
        lookup("com.foo:native-only:1.0");
        result.isEmpty();
    }

    @Test
    void graphPresentRequirementUsesItsDirectVersionAndPolicy() {
        withRepo("repo-requires");

        lookup(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifacts("com.requester:app:1.0");
            q.forArtifact(artifact -> {
                artifact.gav("com.required:lib:2.0");
                artifact.forceConfigVersion("forced");
            });
        });

        result.hasConfigurations(Map.of(
                "com.requester:app:1.0", "com.requester/app/requester",
                "com.required:lib:forced", "com.required/lib/forced"
        ));
    }

    @Test
    void graphAbsentRequirementUsesRequesterVersionAndRetainsItsIdentity() {
        withRepo("repo-requires");

        lookup(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifacts("com.requester:app:1.0", "com.requester:app:1.0");
        });

        result.hasConfigurations(Map.of(
                "com.requester:app:1.0", "com.requester/app/requester",
                "com.required:lib:1.0", "com.required/lib/required-1"
        ));
        assertTrue(repository.isCoveredByRepository(q -> q.forArtifacts("com.aggregate:empty:1.0")));
    }

    // Protects the warning for metadata from another release line. §FS-common-libraries.5.3.1.
    @Test
    void crossLineFallbackWarnsOncePerSelection() {
        withRepo("repo-lines");

        lookup(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifacts("org:lines:3.0");
        });
        result.hasSinglePath("org/lines/2.0.0.Alpha1");
        assertTrue(repository.isCoveredByRepository(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifacts("org:lines:3.0");
        }));

        assertEquals(List.of("org:lines:3.0: Using metadata 2.0.0.Alpha1, which is not tested with any 3.x version,"
                + " so the native image may fail at run time. To use other metadata, override the metadata version of"
                + " this module in the metadata repository configuration."), logger.warnings);
    }

    // Protects same-line selection before a cross-line latest fallback. §FS-common-libraries.5.3.2.
    @Test
    void untestedVersionUsesTheClosestEntryOnItsLine() {
        withRepo("repo-lines");

        lookup(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifacts("org:lines:1.2");
        });

        result.hasSinglePath("org/lines/1.0");
        assertEquals(List.of(), logger.warnings);
    }

    @Test
    void fallbackOnTheSameLineDoesNotWarn() {
        withRepo("repo-lines");

        lookup(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifacts("org:lines:2.0.0.Final");
        });

        result.hasSinglePath("org/lines/2.0.0.Alpha1");
        assertEquals(List.of(), logger.warnings);
    }

    @Test
    void exactAndForcedSelectionsDoNotWarn() {
        withRepo("repo-lines");

        lookup(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifacts("org:lines:1.1");
        });
        result.hasSinglePath("org/lines/1.0");

        lookup(q -> q.forArtifact(artifact -> {
            artifact.gav("org:lines:9.0");
            artifact.forceConfigVersion("2.0.0.Alpha1");
        }));
        result.hasSinglePath("org/lines/2.0.0.Alpha1");

        assertEquals(List.of(), logger.warnings);
    }

    // A direct query for 1.5 would select 1.0; the requester's version keeps the plain fallback.
    @Test
    void requiredSelectionWithTheRequesterVersionDoesNotWarn() {
        withRepo("repo-lines");

        lookup(q -> {
            q.useLatestConfigWhenVersionIsUntested();
            q.forArtifacts("org:app:1.5");
        });

        result.hasConfigurations(Map.of(
                "org:app:1.5", "org/app/app",
                "org:lines:1.5", "org/lines/2.0.0.Alpha1"
        ));
        assertEquals(List.of(), logger.warnings);
    }

    @Test
    void loggerWithoutWarnReceivesWarningsAsMessages() {
        List<String> messages = new ArrayList<>();
        FileSystemRepository.Logger plain = new FileSystemRepository.Logger() {
            @Override
            public void log(String groupId, String artifactId, String version, Supplier<String> message) {
                messages.add(message.get());
            }
        };

        plain.warn("org", "lines", "1.2", () -> "warning");

        assertEquals(List.of("warning"), messages);
    }

    private void lookup(Consumer<? super Query> builder) {
        result = new Result(repository.findConfigurationsFor(builder), repoPath);
    }

    private void lookup(String gav) {
        result = new Result(repository.findConfigurationsFor(gav), repoPath);
    }

    private void withRepo(String id) {
        try {
            repoPath = new File(FileSystemRepositoryTest.class.getResource("/repos/" + id).toURI()).toPath();
            logger = new RecordingLogger();
            repository = new FileSystemRepository(repoPath, logger);
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    private static final class RecordingLogger implements FileSystemRepository.Logger {
        private final List<String> warnings = new ArrayList<>();

        @Override
        public void warn(String groupId, String artifactId, String version, Supplier<String> message) {
            warnings.add(groupId + ":" + artifactId + ":" + version + ": " + message.get());
        }
    }

    private static final class Result {
        private final Path repoPath;
        private final Set<DirectoryConfiguration> configs;

        private Result(Set<DirectoryConfiguration> configs, Path repoPath) {
            this.configs = configs;
            this.repoPath = repoPath;
        }

        public void isEmpty() {
            assertEquals(0, configs.size());
        }

        public void hasSinglePath(String path) {
            assertEquals(1, configs.size());
            assertEquals(repoPath.resolve(path), configs.iterator().next().getDirectory());
        }

        public void hasOverride() {
            for (DirectoryConfiguration config : configs) {
                assertTrue(config.isOverride());
            }
        }

        public void hasNoOverride() {
            for (DirectoryConfiguration config : configs) {
                assertFalse(config.isOverride());
            }
        }

        public void hasConfigurations(Map<String, String> expected) {
            Map<String, String> actual = new HashMap<>();
            for (DirectoryConfiguration config : configs) {
                actual.put(config.getGroupId() + ":" + config.getArtifactId() + ":" + config.getVersion(),
                        repoPath.relativize(config.getDirectory()).toString().replace('\\', '/'));
            }
            assertEquals(expected, actual);
        }
    }
}
