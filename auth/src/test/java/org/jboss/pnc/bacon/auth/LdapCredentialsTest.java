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
package org.jboss.pnc.bacon.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.jboss.pnc.bacon.common.exception.FatalException;
import org.jboss.pnc.bacon.config.ConfigProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

/** The fake op commands are POSIX: cat echoes stdin, printf ignores it and prints fixed output. */
@DisabledOnOs(OS.WINDOWS)
@SuppressWarnings("deprecation")
class LdapCredentialsTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @TempDir
    Path tmp;

    @BeforeEach
    void reset() {
        LdapCredentials.reset();
    }

    // precedence and configured()

    @Test
    void literalUsedWhen1PasswordKeyAbsent() {
        LdapCredentials.setOpCommand(countingCommand("a:b"));

        assertThat(LdapCredentials.usernamePassword(profile("u:p", null))).isEqualTo("u:p");
        assertThat(counter()).doesNotExist();
    }

    @Test
    void onePasswordKeyUsed() {
        LdapCredentials.setOpCommand(countingCommand("a:b"));

        assertThat(LdapCredentials.usernamePassword(profile(null, "{{ op://V/I/f }}"))).isEqualTo("a:b");
    }

    @Test
    void onePasswordKeyWinsOverLiteral() {
        LdapCredentials.setOpCommand(countingCommand("a:b"));

        assertThat(LdapCredentials.usernamePassword(profile("u:p", "{{ op://V/I/f }}"))).isEqualTo("a:b");
    }

    @Test
    void blank1PasswordKeyFallsBackToLiteral() {
        LdapCredentials.setOpCommand(countingCommand("a:b"));

        assertThat(LdapCredentials.usernamePassword(profile("u:p", "  "))).isEqualTo("u:p");
        assertThat(counter()).doesNotExist();
    }

    @Test
    void neitherSetReturnsNull() {
        assertThat(LdapCredentials.usernamePassword(profile(null, null))).isNull();
    }

    @Test
    void configuredWithOnly1PasswordKeyDoesNotRunOp() {
        LdapCredentials.setOpCommand(countingCommand("a:b"));

        assertThat(LdapCredentials.configured(profile(null, "{{ op://V/I/f }}"))).isTrue();
        assertThat(counter()).doesNotExist();
    }

    @Test
    void configuredFalseWithNeither() {
        assertThat(LdapCredentials.configured(profile(null, null))).isFalse();
    }

    @Test
    void noFallbackToLiteralWhenOpFails() {
        LdapCredentials.setOpCommand(List.of("false"));

        assertThatThrownBy(() -> LdapCredentials.usernamePassword(profile("u:p", "{{ op://V/I/f }}")))
                .isInstanceOf(FatalException.class);
    }

    @Test
    void templateWithoutReferenceRejectedBeforeRunningOp() {
        LdapCredentials.setOpCommand(countingCommand("a:b"));

        assertThatThrownBy(() -> LdapCredentials.usernamePassword(profile(null, "op://V/I/f")))
                .isInstanceOf(FatalException.class)
                .hasMessageContaining("no secret reference");
        assertThat(counter()).doesNotExist();
    }

    @Test
    void opNotOnPathReportedBeforeRunning() {
        LdapCredentials.setOpCommand(List.of("op-does-not-exist", "inject"));

        assertThatThrownBy(() -> LdapCredentials.usernamePassword(profile(null, "{{ op://V/I/f }}")))
                .isInstanceOf(FatalException.class)
                .hasMessageContaining("not found on the PATH");
    }

    @Test
    void opWithMissingPathReportedBeforeRunning() {
        LdapCredentials.setOpCommand(List.of("/nonexistent/op", "inject"));

        assertThatThrownBy(() -> LdapCredentials.usernamePassword(profile(null, "{{ op://V/I/f }}")))
                .isInstanceOf(FatalException.class)
                .hasMessageContaining("not found on the PATH");
    }

    @Test
    void isInstalledFindsProgramOnPath() {
        assertThat(LdapCredentials.isInstalled("sh")).isTrue();
    }

    @Test
    void isInstalledFalseForMissingProgram() {
        assertThat(LdapCredentials.isInstalled("op-does-not-exist")).isFalse();
    }

    @Test
    void isInstalledFalseForDirectory() {
        assertThat(LdapCredentials.isInstalled(tmp.toString())).isFalse();
    }

    @Test
    void opRunOnce() throws IOException {
        LdapCredentials.setOpCommand(countingCommand("u:p"));
        ConfigProfile profile = profile(null, "{{ op://V/I/f }}");

        assertThat(LdapCredentials.usernamePassword(profile)).isEqualTo("u:p");
        assertThat(LdapCredentials.usernamePassword(profile)).isEqualTo("u:p");
        assertThat(Files.readAllLines(counter())).hasSize(1);
    }

    // inject()

    @Test
    void templateWrittenToStdin() {
        assertThat(inject(List.of("cat"), "u:p")).isEqualTo("u:p");
    }

    @Test
    void trailingNewlineStripped() {
        assertThat(inject(List.of("printf", "u:p\\n"), "")).isEqualTo("u:p");
    }

    @Test
    void trailingCrlfStripped() {
        assertThat(inject(List.of("printf", "u:p\\r\\n"), "")).isEqualTo("u:p");
    }

    @Test
    void leadingAndTrailingSpacesKept() {
        assertThat(inject(List.of("printf", "u: p "), "")).isEqualTo("u: p ");
    }

    @Test
    void passwordContainingColonKept() {
        assertThat(inject(List.of("printf", "u:p:q"), "")).isEqualTo("u:p:q");
    }

    @Test
    void missingExecutable() {
        assertThatThrownBy(() -> inject(List.of("/nonexistent/op", "inject"), ""))
                .isInstanceOf(FatalException.class)
                .hasMessageContaining("cannot be run");
    }

    @Test
    void nonZeroExit() {
        assertThatThrownBy(() -> inject(List.of("false"), "")).isInstanceOf(FatalException.class)
                .hasMessageContaining("exit code 1");
    }

    @Test
    void earlyExitWithoutReadingStdinReportsExitCode() {
        // larger than the pipe buffer, so writing it fails with a broken pipe
        String template = "x".repeat(1024 * 1024);

        assertThatThrownBy(() -> inject(List.of("sh", "-c", "exit 3"), template)).isInstanceOf(FatalException.class)
                .hasMessageContaining("exit code 3");
    }

    @Test
    void emptyOutput() {
        assertThatThrownBy(() -> inject(List.of("true"), "")).isInstanceOf(FatalException.class);
    }

    @Test
    void noColon() {
        assertThatThrownBy(() -> inject(List.of("printf", "secret"), "")).isInstanceOf(FatalException.class)
                .message()
                .doesNotContain("secret");
    }

    @Test
    void emptyUsername() {
        assertThatThrownBy(() -> inject(List.of("printf", ":p"), "")).isInstanceOf(FatalException.class);
    }

    @Test
    void multiLineOutput() {
        assertThatThrownBy(() -> inject(List.of("printf", "u:p\\nx"), "")).isInstanceOf(FatalException.class)
                .message()
                .doesNotContain("u:p");
    }

    @Test
    void unresolvedReferenceInOutput() {
        assertThatThrownBy(() -> inject(List.of("cat"), "{{ op://V/I/f }}:p")).isInstanceOf(FatalException.class);
    }

    @Test
    void referencePassedThroughUnchanged() {
        assertThatThrownBy(() -> inject(List.of("printf", "op://V/I/f:p"), "")).isInstanceOf(FatalException.class);
    }

    @Test
    void timeoutDestroysProcess() throws Exception {
        Path pid = tmp.resolve("pid");
        List<String> command = List.of("sh", "-c", "echo $$ > \"$1\"; exec sleep 30", "sh", pid.toString());

        assertThatThrownBy(() -> LdapCredentials.inject(command, "", Duration.ofSeconds(2)))
                .isInstanceOf(FatalException.class)
                .hasMessageContaining("did not finish");
        assertExited(pid);
    }

    @Test
    void timeoutWithGrandchildHoldingStdoutReturnsAndDestroysIt() throws Exception {
        Path pid = tmp.resolve("pid");
        // sleep is a grandchild that keeps stdout open
        List<String> command = List.of("sh", "-c", "sleep 30 & echo $! > \"$1\"; wait", "sh", pid.toString());

        assertTimeoutPreemptively(
                Duration.ofSeconds(20),
                () -> assertThatThrownBy(() -> LdapCredentials.inject(command, "", Duration.ofSeconds(2)))
                        .isInstanceOf(FatalException.class)
                        .hasMessageContaining("did not finish"));
        assertExited(pid);
    }

    // config mapping

    @Test
    void onePasswordKeyReadFromYaml() throws IOException {
        String yaml = "name: default\n1passwordLdapUsernamePassword: \"{{ op://Work/PNC LDAP/username }}:x\"\n";

        ConfigProfile profile = new ObjectMapper(new YAMLFactory()).readValue(yaml, ConfigProfile.class);

        assertThat(profile.getOnePasswordLdapUsernamePassword()).isEqualTo("{{ op://Work/PNC LDAP/username }}:x");
    }

    private static String inject(List<String> command, String template) {
        return LdapCredentials.inject(command, template, TIMEOUT);
    }

    private static ConfigProfile profile(String ldap, String onePassword) {
        ConfigProfile profile = new ConfigProfile();
        profile.setLdapUsernamePassword(ldap);
        profile.setOnePasswordLdapUsernamePassword(onePassword);
        return profile;
    }

    /** A command that appends a line to {@link #counter()} each time it runs, then prints {@code output}. */
    private List<String> countingCommand(String output) {
        return List.of("sh", "-c", "echo x >> \"$1\"; printf %s \"$2\"", "sh", counter().toString(), output);
    }

    private Path counter() {
        return tmp.resolve("count");
    }

    private static void assertExited(Path pidFile) throws Exception {
        long pid = Long.parseLong(Files.readString(pidFile, StandardCharsets.UTF_8).trim());
        Optional<ProcessHandle> process = ProcessHandle.of(pid);
        if (process.isPresent()) {
            process.get().onExit().get(10, TimeUnit.SECONDS);
        }
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive)).isNotEqualTo(Optional.of(true));
    }
}
