---
title: "Configuration"
---

* Contents
{:toc}

# Configuring Bacon

An example configuration is present [here](https://github.com/project-ncl/bacon/blob/main/config.yaml)

The default configuration used by `bacon` should be located in folder: `~/.config/pnc-bacon/` with name `config.yaml`. We can specify a different folder for the location of the `config.yaml` via the `-p` flag:

```bash
bacon pnc build cancel -p <alternate folder containing config.yaml> 1000
```

We can specify several profiles in the configuration file. This is useful when dealing with different PNC servers and/or configurations. We can use the `--profile` flag to choose the non-default one:

```bash
bacon pnc build cancel --profile coolProfile 1000
```

# Authentication

To authenticate to PNC Authentication servers, add this to your `config.yaml`:

```yaml
keycloak:
    url: "http://keycloak.com"
    realm: ""
    username: ""

    # if regular user
    clientId: ""

    # if service account
    # clientSecret: ""
```

We also support LDAP authentication as an alternative to keycloak if the PNC
servers are configured to accept LDAP requests:

```yaml
ldapUsernamePassword: username:password
```

To keep the LDAP credentials out of the configuration file, store them in 1Password and use
`1passwordLdapUsernamePassword` instead. Its value is an `op inject` template with 1Password
[secret references](https://developer.1password.com/docs/cli/secret-references/) that resolves to
`username:password`:

```yaml
1passwordLdapUsernamePassword: "{{ op://Work/PNC LDAP/username }}:{{ op://Work/PNC LDAP/password }}"
```

- Quote the value: unquoted, YAML reads `{{ ... }}` as a map and bacon fails with
  `Cannot deserialize value of type java.lang.String from Object value`.
- The `{{ }}` braces are required; a bare `op://...` is rejected. Literal text may be mixed in, e.g.
  `"jdoe:{{ op://Work/PNC LDAP/password }}"`.
- The key name is case-sensitive. A misspelled key is silently ignored, like any unknown key.
- bacon runs the 1Password CLI (`op inject`, which must be on the `PATH`) the first time it needs the
  credentials, at most once per run. The secret is read from `op`'s output and kept only in memory: it is
  never put in an environment variable, a command-line argument, a file or a log.
- `op` must be signed in through the 1Password desktop app integration (interactive use) or a service
  account (`OP_SERVICE_ACCOUNT_TOKEN`, for CI). Other sign-in modes are not supported. With several
  1Password accounts, set `OP_ACCOUNT` to choose one.
- `1passwordLdapUsernamePassword` takes priority over `ldapUsernamePassword`. If `op` fails, bacon fails;
  it does not fall back to `ldapUsernamePassword`. After migrating, delete `ldapUsernamePassword`: bacon
  warns while both are set.

## Setting up the 1Password CLI

### Install `op`

The 1Password CLI is a separate program from the 1Password desktop app. See
[Get started with 1Password CLI](https://developer.1password.com/docs/cli/get-started/) for all platforms;
in short:

| Platform | Command |
|---|---|
| Fedora / RHEL | `sudo dnf install 1password-cli` (after adding the 1Password repository) |
| Debian / Ubuntu | `sudo apt install 1password-cli` (after adding the 1Password repository) |
| macOS | `brew install 1password-cli` |
| Windows | `winget install AgileBits.1Password.CLI` |

Check it is on the `PATH` with `op --version`.

### Sign in

- **Workstation: desktop app integration.** In the 1Password app, enable *Settings → Developer → Integrate
  with 1Password CLI*. The first time bacon needs the credentials, the app asks for approval; bacon waits up
  to 10 minutes for it. Before the first approval, `op whoami` may report `account is not signed in`: that is
  expected, use `op vault list` to trigger the approval and test the setup.
- **CI and containers: service account.** Create a
  [service account](https://developer.1password.com/docs/service-accounts/) with read access to the vault
  holding the item, and set its token as `OP_SERVICE_ACCOUNT_TOKEN` in the environment of bacon (for example
  as a masked CI/CD variable). bacon does not read this variable itself; `op` inherits it from bacon. When it
  is set, `op` uses the service account instead of the desktop app. Service accounts cannot read personal
  vaults (`Private`, `Employee`): keep the item in a shared vault.

### Store and test the credentials

Create a *Login* item with the username and password PNC accepts for LDAP. A reference has the form
`op://<vault>/<item>/<field>`; vault and item names may contain spaces. Check that the template resolves
before using it in bacon:

```bash
op inject <<< '{{ op://Work/PNC LDAP/username }}:{{ op://Work/PNC LDAP/password }}'
```

### Troubleshooting

| Symptom | Likely cause |
|---|---|
| `the 1Password CLI (op) was not found on the PATH` | `op` is not installed, or not on the `PATH` of the process running bacon |
| No output for a long time | bacon is waiting for the approval in the 1Password app (look for a hidden window). If no `op` process is running, the wait is unrelated to 1Password, e.g. the PNC host name does not resolve |
| `op inject failed with exit code ...` | see the `op` error printed just above it: not signed in, wrong vault, item or field name, or no access to the vault |
| `1passwordLdapUsernamePassword did not resolve to username:password` | a field is empty or spans several lines, or the template has no `:` between username and password |
| `HTTP 401 Unauthorized` | `op` worked but PNC rejected the credentials: the item holds another account (for example a personal login instead of the account PNC expects) or an outdated password |

# Internal SCM repositories (GitHub and GitLab)

The git provider is chosen from the repository URL: GitLab when the host contains `gitlab`, GitHub otherwise.

```yaml
githubToken: "github-token"   # GitHub / GitHub Enterprise, 'repo' scope
gitlabToken: "gitlab-token"   # GitLab, 'read_api' scope (or the GITLAB_TOKEN environment variable)
```

`scmSource` chooses where build sources and alignment diffs come from: `auto` (default: the git provider, then PNC
when it fails), `direct` (the git provider only) or `orch` (PNC only, which reads the repository through Reqour; no
git provider access or token needed, but a PNC login with a role that may read builds). See
[the alignment diff guide](alignment-diff.html#where-the-diff-comes-from).

Without a token, public (and on GitLab, internal) repositories are read anonymously. Tokens are only sent to the
repository's own host (after the [URL rewrites](#rewriting-download-urls)), never to a host it redirects to. This
does not cover the git clone PiG makes for javadoc (JGit), which handles its redirects itself.

Sources and alignment diffs are read from the build's internal repository URL, then from the repository's current
internal URL; the external (upstream) URL is not used, as it does not have the aligned commits and tags. The provider
APIs are reached at `https://<host>` of the repository URL; use a URL rewrite for another port or scheme.

# Network timeouts

Connections to SCM hosts, repository managers and bifrost time out after 30 seconds, and SCM hosts must start
answering (status and headers) within 2 minutes; downloading the body itself is not limited. A host that cannot be
reached is not retried with other revisions or credentials, and a token a host rejects is not tried again on it.

# PNC client HTTP timeouts

The PNC REST client used by `bacon` defaults to a **30 second connect timeout**
and a **60 second read timeout**. Some operations can take longer than the read
default to respond — for example generating redacted provenance during
`bacon pnc build download-build-outputs <id> --redacted` — and will otherwise
fail with `java.net.SocketTimeoutException: Read timed out`.

Both timeouts can be overridden without changing `config.yaml`. Each accepts a
value in **milliseconds** and can be set via either a Java system property or an
environment variable:

| Timeout | System property                     | Environment variable                | Default    |
|---------|-------------------------------------|-------------------------------------|------------|
| Read    | `pnc.client.readTimeoutMillis`      | `PNC_CLIENT_READ_TIMEOUT_MILLIS`    | `60000`    |
| Connect | `pnc.client.connectTimeoutMillis`   | `PNC_CLIENT_CONNECT_TIMEOUT_MILLIS` | `30000`    |

Precedence for each timeout is: system property first, then environment
variable, then the built-in default. Values that are missing, blank,
non-numeric, or not strictly positive are ignored (a warning is logged) and the
default is used.

Set the read timeout to 5 minutes via an environment variable:

```bash
export PNC_CLIENT_READ_TIMEOUT_MILLIS=300000
bacon pnc build download-build-outputs <id> --redacted
```

Or via a system property (system properties reach `bacon` through
`JAVA_TOOL_OPTIONS`):

```bash
JAVA_TOOL_OPTIONS="-Dpnc.client.readTimeoutMillis=300000" \
  bacon pnc build download-build-outputs <id> --redacted
```

# Rewriting download URLs

Some URLs that PNC hands out may not be reachable from where `bacon` runs, while
the same service is reachable at another address: the `publicUrl` of built
artifacts, or the bifrost host PNC redirects the alignment log to. URL rewrites
replace the start of such URLs, like git's `url.<base>.insteadOf`:

```yaml
urlRewrites:
  "https://bifrost.example.com": "https://bifrost.internal.example.com:8443"
  "https://indy.example.com/api/content": "https://mirror.example.com/indy"
```

or for a single run, with the global `--url-rewrite <from>=<to>` option
(repeatable, added to the profile's rules):

```bash
bacon pnc build download-build-outputs <id> \
  --url-rewrite https://bifrost.example.com=https://bifrost.internal.example.com:8443
```

- `<from>` and `<to>` are absolute `http(s)` URLs, optionally with a path, and
  without user info, query or fragment.
- A URL matches when its scheme, host and port are the same as `<from>`'s and
  its path starts with `<from>`'s path at a `/` boundary. The matching start is
  replaced by `<to>`; the rest of the path and the query are kept.
- The longest matching `<from>` wins; with the same `<from>`, the command line
  rule wins over the profile's.
- Rewrites apply to the downloads bacon makes itself, and to their redirects:
  built artifacts, PiG downloads, source archives and alignment diffs, bifrost
  logs and, when rules are configured, the alignment log (both the request to
  PNC, so a rule matching the PNC host changes where it is asked, and PNC's
  redirect to bifrost). The PNC REST client itself uses the profile's PNC URL.
- Credentials (`ldapUsernamePassword`, `1passwordLdapUsernamePassword`, `githubToken`, `gitlabToken`) are sent only to the origin of the
  first, rewritten URL, and for the alignment log to the profile's
  `bifrostBaseurl` (rewritten too), never to another host a redirect points to.
- A redirect from `https` to `http` sent by a server is not followed; a rule
  may still rewrite to plain `http`, and a warning is logged when it does.
