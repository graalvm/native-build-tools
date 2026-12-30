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
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * A file or directory of a cache which several projects, and several builds using the same Gradle
 * user home, may create concurrently. It is produced in a private staging directory and then moved
 * into place atomically, so that an entry which exists is always complete. §FS-resources-and-metadata.3.
 */
final class AtomicCacheEntry {
    private static final Logger LOGGER = Logging.getLogger(AtomicCacheEntry.class);
    private static final Map<Path, Object> LOCKS = new ConcurrentHashMap<>();

    private AtomicCacheEntry() {
    }

    /**
     * Returns the entry, creating it first if it doesn't exist.
     *
     * @param entry the path of the entry
     * @param producer creates the contents of the entry
     * @param deleter recursively deletes the staging directory
     * @return the path of the entry
     */
    static Path getOrCreate(Path entry, Producer producer, Consumer<Path> deleter) {
        // Only avoids producing the same entry several times in a build: correctness relies on the atomic move.
        synchronized (LOCKS.computeIfAbsent(entry, key -> new Object())) {
            if (Files.exists(entry)) {
                return entry;
            }
            Path parent = entry.getParent();
            if (Files.exists(parent) && !Files.isDirectory(parent)) {
                throw new RuntimeException("Cache directory path must not exist or must be a directory: " + parent.toAbsolutePath());
            }
            try {
                Files.createDirectories(parent);
                Path stagingDir = Files.createTempDirectory(parent, "staging-");
                try {
                    Path produced = producer.produce(stagingDir);
                    // Windows may refuse to move files which are briefly opened by another process, like a virus scanner.
                    ExponentialBackoff.get().execute(() -> publish(produced, entry));
                } finally {
                    deleteQuietly(stagingDir, deleter);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return entry;
        }
    }

    private static void publish(Path produced, Path entry) throws IOException {
        try {
            Files.move(produced, entry, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // Another build may have published the same entry first, in which case it is complete.
            if (!Files.exists(entry)) {
                throw e;
            }
        }
    }

    // Leftovers are harmless: they must neither fail a build nor hide the reason why it fails.
    private static void deleteQuietly(Path stagingDir, Consumer<Path> deleter) {
        try {
            deleter.accept(stagingDir);
        } catch (RuntimeException e) {
            LOGGER.info("Unable to delete {}", stagingDir, e);
        }
    }

    @FunctionalInterface
    interface Producer {
        /**
         * Creates the contents of an entry.
         *
         * @param stagingDir a private directory
         * @return the complete file or directory to publish, located in the staging directory
         * @throws IOException if the contents can't be created
         */
        Path produce(Path stagingDir) throws IOException;
    }
}
