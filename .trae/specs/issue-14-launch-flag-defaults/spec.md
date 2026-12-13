# Spec — launch-flag defaults (issue #14)

## 1. Problem

Two launch defaults contradict the "do not effectively set a detectable key" rule established by
issue #11:

1. **Certificate errors are ignored by default.**
   - `ChromeDefaults.IGNORE_CERTIFICATE_ERRORS = true` makes every `ChromeOptions` start with
     `--ignore-certificate-errors`.
   - There is no config key for it, so the program "effectively sets" the key and a
     `browser.launch.chrome.args` entry cannot turn it off.
   - `NetworkManager.ignoreHTTPSErrors = true` additionally sends
     `Security.setIgnoreCertificateErrors(true)` on every page, so the behaviour is on both at
     launch and at session level, with no opt-in.
   - A page can observe both: a subresource with an invalid certificate loads normally instead
     of failing.

2. **`--no-sandbox` default contradicts `ChromeDefaults`.**
   - `ChromeDefaults.NO_SANDBOX = false` but `BrowserSettings.noSandbox` read
     `browser.launch.no.sandbox` with default `true`, and `createChromeOptions` copied it, so the
     browser always started with `--no-sandbox`.
   - The comment says it is for VMs (VirtualBox, VMware, WSL) but nothing detects the
     environment: a normal desktop session also gets the flag.

## 2. Requirements

### 2.1 Certificate errors

- `ChromeDefaults.IGNORE_CERTIFICATE_ERRORS` becomes `false`.
- New key `browser.launch.ignore.certificate.errors` (`CapabilityTypes`), default `false`,
  loaded into `ChromeLaunchConfig.ignoreCertificateErrors` and applied by
  `BrowserSettings.createChromeOptions` (`chromeOptions.ignoreCertificateErrors`).
- The session-level CDP path becomes the opt-in: `NetworkManager.ignoreHTTPSErrors` is
  initialised from the same key instead of hard-coded `true`, so a scraper that must traverse a
  bad certificate sets one key and gets both paths; the default session does not send
  `Security.setIgnoreCertificateErrors` at all.
- No engine/session branch; the key is the only switch.

### 2.2 No sandbox

- `BrowserSettings.noSandbox` reads `ChromeLaunchConfig.noSandbox`; the duplicated config read
  with default `true` is removed.
- `ChromeLaunchConfig.noSandbox` defaults to
  `ChromeDefaults.NO_SANDBOX || Runtimes.isNoSandboxRequired()`, where
  `isNoSandboxRequired()` is a concrete environment check: Linux **and** (running as root,
  inside a container, or inside WSL). Those are the cases where Chrome's sandbox cannot be used
  and the process would not start at all.
- An explicit `browser.launch.no.sandbox` always wins (`true` forces the flag, `false` drops it
  even in a container).
- VM detection beyond root/container/WSL is not attempted: there is no reliable signal, and the
  existing key remains the escape hatch (documented).

## 3. Acceptance

- Default launch line contains no `--ignore-certificate-errors` and, on a normal desktop,
  no `--no-sandbox`; on Linux root/container/WSL it contains `--no-sandbox`.
- `browser.launch.ignore.certificate.errors=true` restores the previous certificate behaviour for
  both the launch flag and `Security.setIgnoreCertificateErrors`.
- `browser.launch.no.sandbox` overrides the environment detection in both directions.
- CI jobs that launch Chrome set `BROWSER_LAUNCH_NO_SANDBOX=true` explicitly, so the test runs do
  not depend on whether the runner allows Chrome's sandbox.
- `./mvnw test -pl pulsar-core/pulsar-browser` and `-pl pulsar-core/pulsar-common` pass.
- Docs (`docs/browser-launch-options.md`) list the new key and the new defaults.
- No new dependency; no raw `--ignore-certificate-errors` literal left in forced code.

## 4. Out of scope

- Detecting arbitrary VM products, proxy-level certificate handling, or per-session toggles other
  than the documented key.
- Changing `--disable-geolocation`, `--disable-blink-features` or other already-reviewed flags.
