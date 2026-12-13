# Tasks — launch-flag defaults (issue #14)

## T1. Certificate errors
- [x] `ChromeDefaults.IGNORE_CERTIFICATE_ERRORS = false` with a KDoc explaining the page-visible
      cost and the opt-in key.
- [x] Add `CapabilityTypes.BROWSER_LAUNCH_IGNORE_CERTIFICATE_ERRORS =
      "browser.launch.ignore.certificate.errors"`.
- [x] `ChromeLaunchConfig.ignoreCertificateErrors` (default `ChromeDefaults`), loaded by
      `ChromeLaunchConfig.load`.
- [x] `BrowserSettings.createChromeOptions` applies `chromeOptions.ignoreCertificateErrors`.
- [x] `NetworkManager` takes `ignoreHTTPSErrors` from `BrowserSettings` instead of hard-coding
      `true`; remove the TODO.

## T2. No sandbox
- [x] `Runtimes.isRunningAsRoot()`, `Runtimes.isRunningInWsl()`,
      `Runtimes.isRunningInDocker()` and `Runtimes.isNoSandboxRequired()`
      (Linux and root/container/WSL), using the existing heavy-result cache.
- [x] `ChromeLaunchConfig.noSandbox` defaults to the detected value; an explicit
      `browser.launch.no.sandbox` wins.
- [x] `BrowserSettings.noSandbox` delegates to `launchConfig.noSandbox` (single source).
- [x] `PulsarWebDriver` passes `settings.launchConfig.ignoreCertificateErrors` to `NetworkManager`.
- [x] CI jobs that launch Chrome (`ci`, `nightly`, `release`, including the nightly E2E job) set
      `BROWSER_LAUNCH_NO_SANDBOX=true`, so test runs stay independent of runner sandbox support.

## T3. Tests
- [x] `ChromeDefaultsTest`: ignore-certificate default is false; config key opts in; no-sandbox
      explicit override wins in both directions.
- [x] `BrowserSettingsTests`: `noSandbox` and the command line follow
      `browser.launch.no.sandbox`; `createChromeOptions` carries `ignoreCertificateErrors`.
- [x] `ChromeLauncherTest`: a configured `--ignore-certificate-errors` raw argument is honoured
      now that the program no longer forces it.
- [x] `./mvnw test -pl pulsar-core/pulsar-common` (all tests pass).
- [x] `./mvnw test -pl pulsar-core/pulsar-browser` (751 tests pass).

## T4. Documentation
- [x] `docs/browser-launch-options.md`: new key, updated `no.sandbox` default and environment
      detection, note that `--ignore-certificate-errors` is no longer forced.
