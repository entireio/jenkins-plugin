# Entire Jenkins plugin

Lets Jenkins build repositories hosted on Entire using [its plugin integration points](https://docs.entire.com/guides/api/plugins/overview).

## Setup

Each Jenkins instance acts as its own private Entire plugin, identified by an Ed25519 key that Jenkins generates.

1. In Jenkins, add a credential of kind **Entire plugin key**, with Global scope or in the folder that holds your jobs, so that jobs can use it. The dialog generates a key pair and shows the public key with a copy button. The private key never leaves Jenkins. You can save the credential now and fill in the rest later; **Update credential** shows the public key again.
2. [Register the plugin](https://docs.entire.com/guides/api/plugins/register) with Entire.
3. Install the plugin in your Entire project, then update the credential with:
   - **Plugin slug**: the slug you registered.
   - **Installation ID**: the installation's ID, starting `ins_`.
   - **Core URL**: the Entire Core nearest your Jenkins, in the form `https://{jurisdiction}.auth.entire.io`, for example `https://us.auth.entire.io`.

To rotate the key, add a new credential and register its public key alongside the old one (Entire accepts up to 10). Switch your jobs to the new credential, then remove the old key from the plugin yourself.

### Jobs

- **Multibranch Pipeline**: add an **Entire** branch source, pick the credential, then pick the repository from the list the installation covers.
- **Organization Folder**: add an **Entire installation** navigator and pick the credential. It creates a Multibranch Pipeline for each repository with a `Jenkinsfile`.

Open and draft trail changes become `CHANGE-<n>` jobs, with `CHANGE_BRANCH` and `CHANGE_TARGET` set. Other branches become branch jobs. A branch with an open trail change builds only as its `CHANGE-<n>` job, so each commit is built once; to change that, pick another **Strategy** under **Discover branches**. Branches under `entire/` are skipped. Checkouts use a token minted for that one repository; build agents receive only the token. Installation tokens last 45 minutes, and each step that sends one to an agent gets one with at least 30 minutes left. Git commands that keep using one token for longer, such as inside a long `withCredentials` block, will fail.

### Webhook

Set your plugin's webhook URL in Entire to `https://<your Jenkins>/entire-webhook/`, including the trailing slash. Entire must be able to reach it over HTTPS. Pushes and trail change events then trigger builds without waiting for a scan.

Jenkins accepts deliveries signed by `https://<region>.entire-ci-webhooks.entire.io`. To trust a different domain, start Jenkins with `-Dio.jenkins.plugins.entire.webhook.EntireWebhookAction.trustedDomain=<domain>`.

### Checks

Builds of Entire jobs report to the commit they built as Entire check runs: a "Jenkins" build status, plus anything published through the [Checks API plugin](https://plugins.jenkins.io/checks-api/), such as test results from the JUnit plugin. Failures to report are logged in the build and never fail it.

### Permissions

| Permission | Needed for |
| --- | --- |
| `contents:read` | Checking out code, listing trail changes and finding Jenkinsfiles. Entire also requires it before it sends `ref` and trail change events. |
| `checks:write` | Reporting builds as check runs. |

## Development

Tools are managed with [mise](https://mise.jdx.dev): run `mise install` first.

- `mvn hpi:run` starts a local Jenkins with the plugin loaded at http://localhost:8080/jenkins
- `mvn verify` builds the `.hpi` and runs tests and static checks
- `mvn spotless:apply` formats the code
- `mise run deps:check` compares the Jenkins baseline, BOM and parent POM with the latest releases and lists open security warnings

## TODO

Pilot: one private plugin per Jenkins instance, with events pushed to a public endpoint.

- [x] Credentials type: sign a JWT with the plugin's Ed25519 key, exchange it at `/plugins/{plugin}/installations/{id}/access-tokens`, cache the installation token and re-mint it before expiry
- [x] Check installation token lifetime against long builds, including checkouts on agents: tokens last 45 minutes and are fetched per step, and agents get tokens with at least 30 minutes left
- [x] `SCMSource` for one repository: branches, trail changes as change requests, Jenkinsfile discovery
- [x] `SCMNavigator` for a project's repositories (Organization Folders)
- [x] Webhook endpoint: verify deliveries and turn `ref` and trail change events into `SCMHeadEvent`s
- [x] Report builds and stages as check runs through a checks-api `ChecksPublisher`
- [x] Setup docs for discovery, webhooks and checks, and their permissions
- [x] Try the pilot against a real Entire installation

Later:

- [ ] Checks: cache each repository's API base URL briefly instead of listing the installation's repositories on every publish
- [ ] Checks: make check suite external IDs unique per Jenkins controller, so two controllers sharing an installation can't collide on job name and build number
- [ ] Checks: stop a late asynchronous "queued" status from reopening a build that is already in progress
- [ ] Webhook: cache which credentials configure which installations, instead of scanning every folder on each delivery
- [ ] Webhook: handle installation events (such as repositories added) by rescanning Organization Folders
- [ ] Webhook: check each delivery's `core_url` against trusted Cores, as Entire's docs recommend
- [ ] Webhook tests take 40 to 100 seconds; find out why and speed them up
- [ ] Discovery: list branches through Entire's API instead of `git ls-remote`, once an endpoint accepts the installation's repository IDs
- [ ] Discovery: offer a merge-with-target checkout for trail changes, not only the change's head
- [ ] Discovery: handle two repositories with the same `full_name` (such as a repository and a mirror) in one Organization Folder
