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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import org.jboss.pnc.bacon.common.exception.FatalException;
import org.jboss.pnc.bacon.config.ConfigProfile;

import lombok.extern.slf4j.Slf4j;

/**
 * The LDAP {@code username:password} of a profile, from {@code 1passwordLdapUsernamePassword} or
 * {@code ldapUsernamePassword}.
 * <p>
 * {@code 1passwordLdapUsernamePassword} is an {@code op inject} template. It is resolved by running the 1Password CLI
 * ({@code op inject}, from {@code PATH}) with the template on its stdin and reading the secret from its stdout. The
 * secret is never put in an environment variable, a command-line argument, a file, a log line or an exception message,
 * and is kept only in memory, memoized for the lifetime of the JVM.
 */
@Slf4j
public final class LdapCredentials {

    static final List<String> OP_INJECT = List.of("op", "inject");
    static final Duration OP_TIMEOUT = Duration.ofMinutes(10);

    /** How long to wait for the stdout reader once op has exited; a grandchild may hold stdout open. */
    private static final long READER_WAIT_MILLIS = 1000;

    private static final String NO_REFERENCE = "1passwordLdapUsernamePassword contains no secret reference"
            + " ({{ op://... }})";
    private static final String CANNOT_RUN = "1passwordLdapUsernamePassword is set but the 1Password CLI (op)"
            + " cannot be run";
    private static final String NOT_FOUND = "1passwordLdapUsernamePassword is set but the 1Password CLI (op) was not"
            + " found on the PATH; install it (https://developer.1password.com/docs/cli/get-started/) or remove"
            + " 1passwordLdapUsernamePassword";

    private static final String MALFORMED = "1passwordLdapUsernamePassword did not resolve to username:password";
    private static final String UNREADABLE = "The output of op inject could not be read while resolving"
            + " 1passwordLdapUsernamePassword";
    private static final String INTERRUPTED = "Interrupted while resolving 1passwordLdapUsernamePassword with"
            + " op inject";

    /** Resolved values, keyed by template. Guarded by the class lock. */
    private static final Map<String, String> resolved = new HashMap<>();
    private static List<String> opCommand = OP_INJECT;

    private LdapCredentials() {
    }

    /**
     * Whether the profile has LDAP credentials. Never runs {@code op}.
     *
     * @param profile the profile
     * @return true when {@code 1passwordLdapUsernamePassword} (not blank) or {@code ldapUsernamePassword} is set
     */
    public static boolean configured(ConfigProfile profile) {
        return hasTemplate(profile) || profile.getLdapUsernamePassword() != null;
    }

    /**
     * The {@code username:password} of the profile. Runs {@code op inject} the first time it is called for a given
     * {@code 1passwordLdapUsernamePassword}; later calls return the memoized value.
     *
     * @param profile the profile
     * @return the resolved {@code 1passwordLdapUsernamePassword} when set (not blank), else
     *         {@code ldapUsernamePassword}, else null
     * @throws FatalException when {@code op} cannot resolve the template; there is no fallback to
     *         {@code ldapUsernamePassword}
     */
    public static String usernamePassword(ConfigProfile profile) {
        if (!hasTemplate(profile)) {
            return profile.getLdapUsernamePassword();
        }
        return resolve(profile.getOnePasswordLdapUsernamePassword(), profile.getLdapUsernamePassword() != null);
    }

    /**
     * For tests only: set the command run instead of {@code op inject}, and forget resolved values.
     *
     * @param command the command, or null to restore {@code op inject}
     */
    @Deprecated
    public static synchronized void setOpCommand(List<String> command) {
        opCommand = command == null ? OP_INJECT : List.copyOf(command);
        resolved.clear();
    }

    /** For tests: restore {@code op inject} and forget resolved values. */
    @SuppressWarnings("deprecation")
    static void reset() {
        setOpCommand(null);
    }

    private static boolean hasTemplate(ConfigProfile profile) {
        String template = profile.getOnePasswordLdapUsernamePassword();
        return template != null && !template.isBlank();
    }

    private static synchronized String resolve(String template, boolean literalIgnored) {
        String value = resolved.get(template);
        if (value != null) {
            return value;
        }
        if (literalIgnored) {
            log.warn(
                    "Both 1passwordLdapUsernamePassword and ldapUsernamePassword are set: ldapUsernamePassword is"
                            + " ignored, remove it from the configuration file");
        }
        if (!template.contains("{{")) {
            throw new FatalException(NO_REFERENCE);
        }
        if (!isInstalled(opCommand.get(0))) {
            throw new FatalException(NOT_FOUND);
        }
        log.debug("Resolving 1passwordLdapUsernamePassword with op inject");
        value = inject(opCommand, template, OP_TIMEOUT);
        resolved.put(template, value);
        return value;
    }

    /**
     * Whether {@code program} is an executable file, looked up on {@code PATH} unless it contains a path separator.
     * The program is not run, so this never triggers a 1Password prompt.
     */
    static boolean isInstalled(String program) {
        if (program.contains(File.separator)) {
            return isExecutableFile(program);
        }
        String path = System.getenv("PATH");
        if (path == null) {
            return false;
        }
        String pathExt = System.getenv("PATHEXT");
        List<String> suffixes = pathExt == null ? List.of("")
                : Stream.concat(Stream.of(""), Stream.of(pathExt.split(File.pathSeparator))).toList();
        for (String dir : path.split(File.pathSeparator)) {
            if (dir.isEmpty()) {
                continue;
            }
            for (String suffix : suffixes) {
                if (isExecutableFile(Path.of(dir, program + suffix).toString())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isExecutableFile(String file) {
        try {
            Path path = Path.of(file);
            return Files.isRegularFile(path) && Files.isExecutable(path);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    /**
     * Run {@code opCommand} with {@code template} on its stdin and return its stdout as a {@code username:password}.
     * The environment is inherited unchanged, stderr goes to Bacon's stderr, and no shell is involved.
     *
     * @param opCommand the command, {@code [op, inject]} in production
     * @param template the {@code op inject} template
     * @param timeout how long to wait for the command
     * @return the output without its trailing newline
     * @throws FatalException when the command cannot run, fails, times out or prints something that is not a single
     *         {@code username:password} line; the message never contains the output
     */
    static String inject(List<String> opCommand, String template, Duration timeout) {
        Process process;
        try {
            process = new ProcessBuilder(opCommand).redirectOutput(ProcessBuilder.Redirect.PIPE)
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .start();
        } catch (IOException e) {
            throw new FatalException(CANNOT_RUN, e);
        }

        // read stdout before writing stdin so that the two pipes cannot block each other
        CompletableFuture<byte[]> stdout = CompletableFuture
                .supplyAsync(() -> readAll(process.getInputStream()), LdapCredentials::startDaemon);

        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(template.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // typically a broken pipe: op exited without reading its input; its exit code is reported below
            log.debug("Could not write the template to op inject: {}", e.getMessage());
        }

        byte[] output;
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                destroy(process);
                throw new FatalException(
                        "op inject did not finish within {} while resolving 1passwordLdapUsernamePassword",
                        describe(timeout));
            }
            int exitCode = process.exitValue();
            if (exitCode != 0) {
                throw new FatalException(
                        "op inject failed with exit code {} while resolving 1passwordLdapUsernamePassword; see its"
                                + " error output above",
                        exitCode);
            }
            output = stdout.get(READER_WAIT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroy(process);
            throw new FatalException(INTERRUPTED, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new FatalException(UNREADABLE, e);
        }
        return parse(new String(output, StandardCharsets.UTF_8));
    }

    /**
     * Strip one trailing {@code \n} or {@code \r\n} and check the rest is a single {@code username:password} line
     * with a non-empty username and no unresolved {@code op://} reference. Nothing else is trimmed.
     */
    private static String parse(String output) {
        String value = output;
        if (value.endsWith("\r\n")) {
            value = value.substring(0, value.length() - 2);
        } else if (value.endsWith("\n")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.indexOf(':') <= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0
                || value.contains("op://")) {
            throw new FatalException(MALFORMED);
        }
        return value;
    }

    private static byte[] readAll(InputStream in) {
        try (in) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void startDaemon(Runnable runnable) {
        Thread thread = new Thread(runnable, "op-inject-stdout");
        thread.setDaemon(true);
        thread.start();
    }

    /** Kill the process and the processes it started; descendants first, they cannot be found once it is gone. */
    private static void destroy(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static String describe(Duration timeout) {
        long minutes = timeout.toMinutes();
        return minutes > 0 && timeout.equals(Duration.ofMinutes(minutes)) ? minutes + " minutes"
                : timeout.toMillis() + " ms";
    }
}
