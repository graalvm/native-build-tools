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

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads release lines and order from version strings. §FS-common-libraries.5.3.
 */
final class VersionLines {
    private static final Pattern LEADING_NUMBERS = Pattern.compile("\\d+(?:\\.\\d+)*");

    private VersionLines() {
    }

    /**
     * Returns the dot-separated numbers at the start of a version, such as 4, 2, 21 for 4.2.21.Final.
     *
     * @param version the version string
     * @return the leading numbers, or an empty list if the version does not start with a digit
     */
    static List<BigInteger> leadingNumbers(String version) {
        List<BigInteger> numbers = new ArrayList<>();
        if (version == null) {
            return numbers;
        }
        Matcher matcher = LEADING_NUMBERS.matcher(version);
        if (matcher.lookingAt()) {
            for (String number : matcher.group().split("\\.")) {
                numbers.add(new BigInteger(number));
            }
        }
        return numbers;
    }

    /**
     * Returns the major line of a version: its first leading number.
     *
     * @param version the version string
     * @return the major line, or empty if the version does not start with a digit
     */
    static Optional<String> major(String version) {
        return line(version, 1);
    }

    /**
     * Returns the minor line of a version: its first two leading numbers.
     *
     * @param version the version string
     * @return the minor line, or empty if the version does not start with two numbers
     */
    static Optional<String> minor(String version) {
        return line(version, 2);
    }

    /**
     * Returns whether a candidate version is closer to the requested one than the current choice:
     * the highest version not above the requested one wins, otherwise the lowest above it. Ties keep
     * the current choice.
     *
     * @param candidate the leading numbers of the candidate version
     * @param current the leading numbers of the current choice
     * @param requested the leading numbers of the requested version
     * @return true if the candidate should replace the current choice
     */
    static boolean isCloser(List<BigInteger> candidate, List<BigInteger> current, List<BigInteger> requested) {
        boolean candidateNotAbove = compare(candidate, requested) <= 0;
        boolean currentNotAbove = compare(current, requested) <= 0;
        if (candidateNotAbove != currentNotAbove) {
            return candidateNotAbove;
        }
        int order = compare(candidate, current);
        return candidateNotAbove ? order > 0 : order < 0;
    }

    /**
     * Orders versions by their leading numbers, one by one, with a missing number counting as zero.
     *
     * @param left the leading numbers of the first version
     * @param right the leading numbers of the second version
     * @return a negative number, zero, or a positive number as left is lower, equal, or higher
     */
    static int compare(List<BigInteger> left, List<BigInteger> right) {
        for (int i = 0; i < Math.max(left.size(), right.size()); i++) {
            BigInteger leftNumber = i < left.size() ? left.get(i) : BigInteger.ZERO;
            BigInteger rightNumber = i < right.size() ? right.get(i) : BigInteger.ZERO;
            int order = leftNumber.compareTo(rightNumber);
            if (order != 0) {
                return order;
            }
        }
        return 0;
    }

    private static Optional<String> line(String version, int length) {
        List<BigInteger> numbers = leadingNumbers(version);
        if (numbers.size() < length) {
            return Optional.empty();
        }
        StringBuilder line = new StringBuilder(numbers.get(0).toString());
        for (int i = 1; i < length; i++) {
            line.append('.').append(numbers.get(i));
        }
        return Optional.of(line.toString());
    }
}
