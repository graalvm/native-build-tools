/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Protects how release lines are read from version strings. §FS-common-libraries.5.3.
class VersionLinesTest {

    @Test
    void majorLineIsTheLeadingNumber() {
        assertEquals(Optional.of("4"), VersionLines.major("4.2.21.Final"));
        assertEquals(Optional.of("5"), VersionLines.major("5.0.0.Alpha2"));
        assertEquals(Optional.of("33"), VersionLines.major("33.7.0-jre"));
        assertEquals(Optional.of("1"), VersionLines.major("1.0-rc5"));
        assertEquals(Optional.of("2018"), VersionLines.major("2018-10-05T23-44-12-5313ccd"));
        assertEquals(Optional.of("7"), VersionLines.major("07.1"));
        assertEquals(Optional.of("0"), VersionLines.major("0.8.311"));
    }

    @Test
    void leadingNumbersStopAtTheFirstOtherCharacter() {
        assertEquals(numbers(4, 2, 21), VersionLines.leadingNumbers("4.2.21.Final"));
        assertEquals(numbers(33, 7, 0), VersionLines.leadingNumbers("33.7.0-jre"));
        assertEquals(numbers(1, 0), VersionLines.leadingNumbers("1.0-rc5"));
        assertEquals(numbers(), VersionLines.leadingNumbers("r10"));
    }

    @Test
    void minorLineIsTheFirstTwoNumbers() {
        assertEquals(Optional.of("4.2"), VersionLines.minor("4.2.21.Final"));
        assertEquals(Optional.of("5.0"), VersionLines.minor("5.0.0.Alpha2"));
        assertEquals(Optional.of("2.0"), VersionLines.minor("2.0"));
        assertEquals(Optional.empty(), VersionLines.minor("7"));
        assertEquals(Optional.empty(), VersionLines.minor("r10"));
    }

    @Test
    void missingNumbersCountAsZero() {
        assertEquals(0, VersionLines.compare(numbers(4, 2), numbers(4, 2, 0)));
        assertTrue(VersionLines.compare(numbers(4, 2, 10), numbers(4, 2, 9)) > 0);
        assertTrue(VersionLines.compare(numbers(4, 1, 141), numbers(4, 2)) < 0);
    }

    @Test
    void closestPrefersTheHighestVersionNotAboveTheRequestedOne() {
        List<BigInteger> requested = numbers(4, 2, 7);
        assertTrue(VersionLines.isCloser(numbers(4, 2, 3), numbers(4, 2, 0), requested));
        assertTrue(VersionLines.isCloser(numbers(4, 2, 7), numbers(4, 2, 3), requested));
        assertTrue(VersionLines.isCloser(numbers(4, 2, 3), numbers(4, 2, 10), requested));
        assertFalse(VersionLines.isCloser(numbers(4, 2, 10), numbers(4, 2, 3), requested));
        assertTrue(VersionLines.isCloser(numbers(4, 2, 8), numbers(4, 2, 10), requested));
        assertFalse(VersionLines.isCloser(numbers(4, 2, 3), numbers(4, 2, 3), requested));
    }

    @Test
    void versionWithoutLeadingDigitHasNoMajorLine() {
        assertEquals(Optional.empty(), VersionLines.major("r10"));
        assertEquals(Optional.empty(), VersionLines.major("stable"));
        assertEquals(Optional.empty(), VersionLines.major(""));
        assertEquals(Optional.empty(), VersionLines.major(null));
    }

    private static List<BigInteger> numbers(long... values) {
        List<BigInteger> numbers = new ArrayList<>();
        for (long value : values) {
            numbers.add(BigInteger.valueOf(value));
        }
        return numbers;
    }
}
