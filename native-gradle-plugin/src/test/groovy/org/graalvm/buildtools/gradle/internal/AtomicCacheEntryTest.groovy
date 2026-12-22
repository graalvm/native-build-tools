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
package org.graalvm.buildtools.gradle.internal

import spock.lang.Issue
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

// Cache entries only become visible once complete. §FS-resources-and-metadata.3.
@Issue("https://github.com/graalvm/native-build-tools/issues/1067")
class AtomicCacheEntryTest extends Specification {
    private static final Consumer<Path> DELETER = { Path dir -> assert dir.toFile().deleteDir() }

    @TempDir
    Path testDirectory

    Path getEntry() {
        testDirectory.resolve("key/repository")
    }

    def "concurrent requests produce an entry once and only see it complete"() {
        given:
        int requests = 8
        def executor = Executors.newFixedThreadPool(requests)
        def start = new CountDownLatch(requests)
        def produced = new AtomicInteger()

        when:
        def contents = (1..requests).collect {
            executor.submit({
                start.countDown()
                start.await()
                def result = AtomicCacheEntry.getOrCreate(entry, { Path staging ->
                    produced.incrementAndGet()
                    def dir = Files.createDirectory(staging.resolve("repository"))
                    dir.resolve("first").toFile().text = "1"
                    Thread.sleep(200)
                    dir.resolve("last").toFile().text = "2"
                    dir
                }, DELETER)
                result.toFile().list().sort()
            } as Callable<List<String>>)
        }*.get(30, TimeUnit.SECONDS)

        then:
        contents.every { it == ["first", "last"] }
        produced.get() == 1
        entry.parent.toFile().list() == ["repository"]

        cleanup:
        executor?.shutdownNow()
    }

    def "uses the entry of another process which publishes it first"() {
        when:
        def result = AtomicCacheEntry.getOrCreate(entry, { Path staging ->
            // The other process doesn't take part in the locking
            Files.createDirectory(entry)
            entry.resolve("content").toFile().text = "other"
            directoryWith(staging, "own")
        }, DELETER)

        then:
        result == entry
        entry.resolve("content").toFile().text == "other"
        entry.parent.toFile().list() == ["repository"]
    }

    def "a failure publishes nothing and the next request starts over"() {
        when:
        AtomicCacheEntry.getOrCreate(entry, { Path staging ->
            directoryWith(staging, "partial")
            throw new IOException("interrupted")
        }, DELETER)

        then:
        def e = thrown(UncheckedIOException)
        e.cause.message == "interrupted"
        entry.parent.toFile().list().length == 0

        when:
        AtomicCacheEntry.getOrCreate(entry, { Path staging -> directoryWith(staging, "complete") }, DELETER)

        then:
        entry.resolve("content").toFile().text == "complete"
    }

    def "a cleanup failure doesn't affect a published entry"() {
        when:
        def result = AtomicCacheEntry.getOrCreate(entry, { Path staging -> directoryWith(staging, "complete") },
            { throw new IllegalStateException("locked") })

        then:
        result.resolve("content").toFile().text == "complete"
    }

    def "a cleanup failure doesn't hide the original failure"() {
        when:
        AtomicCacheEntry.getOrCreate(entry, { throw new IOException("original") },
            { throw new IllegalStateException("locked") })

        then:
        def e = thrown(UncheckedIOException)
        e.cause.message == "original"
    }

    private static Path directoryWith(Path staging, String content) {
        def dir = Files.createDirectory(staging.resolve("repository"))
        dir.resolve("content").toFile().text = content
        dir
    }
}
