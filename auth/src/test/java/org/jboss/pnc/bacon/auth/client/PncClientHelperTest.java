/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2018 Red Hat, Inc., and individual contributors
 * as indicated by the @author tags.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jboss.pnc.bacon.auth.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.jboss.pnc.bacon.auth.LdapCredentials;
import org.jboss.pnc.bacon.config.Config;
import org.jboss.pnc.bacon.config.ConfigProfile;
import org.jboss.pnc.client.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class PncClientHelperTest {

    private static final String SOURCE = "pnc.client.readTimeoutMillis/PNC_CLIENT_READ_TIMEOUT_MILLIS";

    @TempDir
    Path tmp;

    @AfterEach
    @SuppressWarnings("deprecation")
    void resetConfig() {
        Config.setInstance(null);
        LdapCredentials.setOpCommand(null);
    }

    @Test
    void basicAuthKeepsPasswordContainingColon() {
        Configuration.BasicAuth basicAuth = PncClientHelper.basicAuth("u:p:q");

        assertEquals("u", basicAuth.getUsername());
        assertEquals("p:q", basicAuth.getPassword());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void authenticationFilterDoesNotRunOp() {
        use1PasswordProfileWithCountingOp();

        PncClientHelper.authenticationFilter();

        assertFalse(Files.exists(counter()));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void authorizationHeaderResolves1PasswordKey() {
        use1PasswordProfileWithCountingOp();

        // dTpw is base64 of u:p
        assertEquals(Optional.of("Basic dTpw"), PncClientHelper.authorizationHeader());
    }

    @Test
    void parseTimeoutMillisReturnsPositiveValue() {
        assertEquals(300000L, PncClientHelper.parseTimeoutMillis("300000", SOURCE));
    }

    @Test
    void parseTimeoutMillisTrimsWhitespace() {
        assertEquals(60000L, PncClientHelper.parseTimeoutMillis("  60000  ", SOURCE));
    }

    @Test
    void parseTimeoutMillisReturnsNullForNull() {
        assertNull(PncClientHelper.parseTimeoutMillis(null, SOURCE));
    }

    @Test
    void parseTimeoutMillisReturnsNullForBlank() {
        assertNull(PncClientHelper.parseTimeoutMillis("   ", SOURCE));
    }

    @Test
    void parseTimeoutMillisReturnsNullForNonNumeric() {
        assertNull(PncClientHelper.parseTimeoutMillis("not-a-number", SOURCE));
    }

    @Test
    void parseTimeoutMillisReturnsNullForZero() {
        assertNull(PncClientHelper.parseTimeoutMillis("0", SOURCE));
    }

    @Test
    void parseTimeoutMillisReturnsNullForNegative() {
        assertNull(PncClientHelper.parseTimeoutMillis("-1", SOURCE));
    }

    @Test
    void resolveTimeoutOverrideReadsSystemProperty() {
        String property = "test.pnc.client.readTimeoutMillis";
        String previous = System.getProperty(property);
        System.setProperty(property, "120000");
        try {
            assertEquals(120000L, PncClientHelper.resolveTimeoutOverride(property, "TEST_PNC_UNSET_ENV_VAR"));
        } finally {
            restoreProperty(property, previous);
        }
    }

    @Test
    void resolveTimeoutOverrideReturnsNullWhenUnset() {
        // Neither the system property nor the environment variable are expected to be set in CI.
        assertNull(
                PncClientHelper
                        .resolveTimeoutOverride("test.pnc.client.unsetTimeoutMillis", "TEST_PNC_UNSET_ENV_VAR"));
    }

    @Test
    void resolveTimeoutOverrideIgnoresInvalidSystemProperty() {
        String property = "test.pnc.client.invalidTimeoutMillis";
        String previous = System.getProperty(property);
        System.setProperty(property, "bogus");
        try {
            assertNull(PncClientHelper.resolveTimeoutOverride(property, "TEST_PNC_UNSET_ENV_VAR"));
        } finally {
            restoreProperty(property, previous);
        }
    }

    @SuppressWarnings("deprecation")
    private void use1PasswordProfileWithCountingOp() {
        LdapCredentials.setOpCommand(
                List.of("sh", "-c", "echo x >> \"$1\"; printf u:p", "sh", counter().toString()));
        ConfigProfile profile = new ConfigProfile();
        profile.setOnePasswordLdapUsernamePassword("{{ op://V/I/f }}");
        Config config = new Config();
        config.setActiveProfile(profile);
        Config.setInstance(config);
    }

    private Path counter() {
        return tmp.resolve("count");
    }

    private static void restoreProperty(String property, String previous) {
        if (previous == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, previous);
        }
    }
}
