/*
 * Copyright (c) 2021, 2021 Oracle and/or its affiliates. All rights reserved.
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

import org.graalvm.buildtools.gradle.fixtures.AbstractFunctionalTest
import spock.lang.Issue
import spock.lang.Unroll

class JavaApplicationWithResourcesFunctionalTest extends AbstractFunctionalTest {
    @Unroll("can build an application which uses resources using #pattern with JUnit Platform #junitVersion")
    def "can build an application which uses resources"() {
        def nativeApp = getExecutableFile("build/native/nativeCompile/java-application")
        debug = true
        given:
        withSample("java-application-with-resources")

        buildFile << config
        buildFile << """
            graalvmNative {
                binaries.all { verbose = true }
            }
        """

        when:
        run 'nativeCompile'

        then:
        tasks {
            succeeded ':jar', ':nativeCompile'
            doesNotContain ':build', ':run'
        }

        and:
        nativeApp.exists()

        when:
        def process = execute(nativeApp)

        then:
        process.output.contains "Hello, native!"

        and:
        matches(file("build/native/generated/generateResourcesConfigFile/resource-config.json").text, '''{
  "resources": {
    "includes": [
      {
        "pattern": "\\\\Qmessage.txt\\\\E"
      }
    ],
    "excludes": []
  },
  "bundles": []
}''')

        where:
        junitVersion = System.getProperty('versions.junit')
        [pattern, config] << [["explicit resource declaration", """
graalvmNative {
    binaries {
        main {
            resources {
                includedPatterns.add(java.util.regex.Pattern.quote("message.txt"))
            }
        }
    }
}
"""],
                                          ["detected", """
graalvmNative {
    binaries {
        main {
            resources {
                autodetection {
                    enabled = true
                    restrictToProjectDependencies = false
                    detectionExclusionPatterns.add("META-INF/.*")
                }
            }
        }
    }
}
"""
                                          ],
                                          ["project local detection only", """
graalvmNative {
    binaries {
        main {
            resources {
                autodetection {
                    enabled = true
                    restrictToProjectDependencies = true
                }
            }
        }
    }
}
"""
                                          ]
        ]
    }

    // Protects default test-resource wiring for nativeTest. §FS-native-tests.1.
    @Issue("https://github.com/graalvm/native-build-tools/issues/537")
    def "native tests include test resources without explicit resource configuration"() {
        given:
        withSample("java-application-with-resources")
        file("src/test/resources/db").mkdirs()
        file("src/test/resources/db/mysql_conf_override").text = "native-test-resource"
        file("src/test/java/org/graalvm/demo/Issue537Test.java").text = """
package org.graalvm.demo;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class Issue537Test {
    @Test
    void testResourceDirectoryIsAvailableInNativeTest() throws Exception {
        try (InputStream input = Thread.currentThread().getContextClassLoader().getResourceAsStream("db/mysql_conf_override")) {
            assertNotNull(input);
            assertEquals("native-test-resource", new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
"""

        when:
        run 'nativeTest'

        then:
        tasks {
            succeeded ':jar', ':nativeTest'
            doesNotContain ':build', ':run'
        }

        and:
        contains(file("build/native/generated/generateTestResourcesConfigFile/resource-config.json").text, '"pattern": "\\\\Qdb/mysql_conf_override\\\\E"')
    }

    // Native-test-specific exclusions must extend, rather than replace, the resource detection defaults. §FS-native-tests.1.
    def "native test resource detection retains default exclusions"() {
        given:
        withSample("java-application-with-resources")
        file("src/test/resources/META-INF/services").mkdirs()
        file('src/test/resources/META-INF/services/org.graalvm.demo.ResourceDetectionExclusionsTest$ExampleService').text =
                'org.graalvm.demo.ResourceDetectionExclusionsTest$ExampleServiceProvider'
        file("src/test/resources/META-INF/native-image/example").mkdirs()
        file("src/test/resources/META-INF/native-image/example/reachability-metadata.json").text = '{}'
        file("src/test/java/org/graalvm/demo/ResourceDetectionExclusionsTest.java").text = """
package org.graalvm.demo;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResourceDetectionExclusionsTest {
    @Test
    void loadsServiceProvider() throws Exception {
        String serviceResource = "META-INF/services/" + ExampleService.class.getName();
        assertEquals(1, Collections.list(ResourceDetectionExclusionsTest.class.getClassLoader().getResources(serviceResource)).size());
        assertEquals(1, ServiceLoader.load(ExampleService.class).stream().count());
    }

    public interface ExampleService {
    }

    public static final class ExampleServiceProvider implements ExampleService {
    }
}
"""

        when:
        run 'nativeTest'

        then:
        tasks {
            succeeded ':jar', ':nativeTest'
            doesNotContain ':build', ':run'
        }

        and:
        def resourceConfig = file("build/native/generated/generateTestResourcesConfigFile/resource-config.json").text
        !resourceConfig.contains("META-INF/services/")
        !resourceConfig.contains("META-INF/native-image/")
    }

    @Unroll("can run native tests which uses resources using #pattern with JUnit Platform #junitVersion")
    def "can run native tests which uses resources"() {
        given:
        withSample("java-application-with-resources")

        buildFile << config

        when:
        run 'nativeTest'

        then:
        tasks {
            succeeded ':jar', ':nativeTest'
            doesNotContain ':build', ':run'
        }

        and:
        matches(file("build/native/generated/generateTestResourcesConfigFile/resource-config.json").text, '''{
  "resources": {
    "includes": [
      {
        "pattern": "\\\\Qmessage.txt\\\\E"
      },
      {
        "pattern": "\\\\Qorg/graalvm/demo/expected.txt\\\\E"
      }
    ],
    "excludes": []
  },
  "bundles": []
}''')

        where:
        junitVersion = System.getProperty('versions.junit')
        [pattern, config] << [["explicit resource declaration", """
graalvmNative {
    binaries {
        test {
            resources {
                includedPatterns.add(java.util.regex.Pattern.quote("message.txt"))
                includedPatterns.add(java.util.regex.Pattern.quote("org/graalvm/demo/expected.txt"))
            }
        }
    }
}
"""],
                                          ["detected", """
graalvmNative {
    binaries {
        test {
            resources {
                autodetection {
                    enabled = true
                    detectionExclusionPatterns.addAll("META-INF/.*", "junit-platform-unique-ids.*")
                }
            }
        }
    }
}
"""
                                          ]
        ]
    }

    def "scans resources of jar file even if it includes a native-image/resources-config.json file"() {
        def nativeApp = getExecutableFile("build/native/nativeCompile/java-application")
        debug = true
        given:
        withSample("java-application-with-resources")

        def resourcesFile = file("src/main/resources/META-INF/native-image/app/resource-config.json")
        resourcesFile.parentFile.mkdirs()
        resourcesFile << """
{
  "resources": {
    "includes": [],
    "excludes": []
  },
  "bundles": []
}
        """

        buildFile << """
            graalvmNative {
                binaries {
                    main {
                        verbose = true
                        resources {
                            autodetection {
                                enabled = true
                                ignoreExistingResourcesConfigFile = true
                            }
                        }
                    }
                }
            }
        """

        when:
        run 'nativeCompile'

        then:
        tasks {
            succeeded ':jar', ':nativeCompile'
            doesNotContain ':build', ':run'
        }

        and:
        nativeApp.exists()

        and:
        matches(file("build/native/generated/generateResourcesConfigFile/resource-config.json").text, '''{
  "resources": {
    "includes": [
      {
        "pattern": "\\\\Qmessage.txt\\\\E"
      }
    ],
    "excludes": []
  },
  "bundles": []
}''')

        when:
        def process = execute(nativeApp)

        then:
        process.output.contains "Hello, native!"

        where:
        junitVersion = System.getProperty('versions.junit')
    }
}
