# Entire Jenkins plugin

Lets Jenkins build repositories hosted on Entire using [its plugin integration points](https://docs.entire.com/guides/api/plugins/overview).

## Setup

Each Jenkins instance acts as its own private Entire plugin, identified by an Ed25519 key that Jenkins generates. **Connect to Entire** creates that plugin from Entire's Jenkins plugin template. You can also register it by hand.

### Connect to Entire

1. Open **Manage Jenkins » Connect to Entire**. To keep the credential with one folder's jobs, use **Connect to Entire** in that folder instead.
2. Choose **Connect to Entire**. On an https Jenkins URL, untick **Entire can send webhooks to** that URL if Entire cannot reach it from the internet. Jenkins then finds changes by scanning instead of through webhooks.
3. In Entire, pick the project and repositories, and consent. Entire returns you to Jenkins, which adds an **Entire plugin key** credential with a new key, the plugin slug, installation ID and Core URL. The private key never leaves Jenkins. The credential is named after the project, such as `entire-acme` with the description `Entire: acme (GitHub)`, plus `-2` and so on if that ID is taken.
4. Jenkins lists the repositories the installation covers. Choose **Create Organization Folder** to build all of them in a folder named after the credential, or **Create Multibranch Pipeline** beside a repository to build only that one. You can also create a Multibranch Pipeline under **New Item**: add an Entire branch source and pick the credential and repository.

The credential's **Update credential** dialog links to the installation in Entire.

Entire derives this Jenkins's webhook and return URLs from the **Jenkins URL** under **Manage Jenkins » System**, including any path prefix. If it is not set, the Connect page offers to set it to the URL your browser is using. Start from that URL: the connection belongs to your browser session there. On plain HTTP, other than to `localhost`, Entire cannot return you to Jenkins. It opens in a new tab and shows a connection code instead: paste it on the Connect page within 5 minutes.

Finish within 10 minutes of choosing **Connect to Entire**. Connecting needs the Credentials **Create** permission where the credential is stored, and creating the Organization Folder needs **Job Create**. Choosing **Entire plugin key** under **Add Credentials** also offers Connect.

To connect an existing credential again, choose **Connect again** in its **Update credential** dialog. That needs the Credentials **Update** permission. Each connection creates a new Entire plugin and gives the credential a new key. The credential keeps its ID, so jobs keep using it. Connecting again leaves the earlier plugin in Entire: remove it there.

Jenkins itself, not only your browser, must reach Entire over HTTPS to start a connection, to check the connection code and to list repositories. It uses the proxy under **Manage Jenkins » System**.

Jenkins accepts connection codes signed by `https://<jurisdiction>.auth.entire.io`. To trust a different domain, start Jenkins with `-Dio.jenkins.plugins.entire.connect.EntireConnectAction.trustedCoreDomain=<domain>`. `webAppUrl` (default `https://entire.com`) and `template` (default `jenkins`) on the same class point Connect at another Entire or template.

### Register by hand

1. Add a credential of kind **Entire plugin key** and open **Register by hand**. The dialog generates a key pair and shows the public key with a copy button. You can save the credential now and fill in the rest later; **Update credential** shows the public key again.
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

Connect sets the webhook URL for you. For a plugin registered by hand, set its webhook URL in Entire to `https://<your Jenkins>/entire-webhook/`, including the trailing slash. Entire must be able to reach it over HTTPS. Pushes and trail change events then trigger builds without waiting for a scan.

Jenkins accepts deliveries signed by `https://<region>.entire-ci-webhooks.entire.io`. To trust a different domain, start Jenkins with `-Dio.jenkins.plugins.entire.webhook.EntireWebhookAction.trustedDomain=<domain>`.

### Checks

Builds of Entire jobs report to the commit they built as Entire check runs: a "Jenkins" build status, plus anything published through the [Checks API plugin](https://plugins.jenkins.io/checks-api/), such as test results from the JUnit plugin. Failures to report are logged in the build and never fail it.

### Permissions

| Permission | Needed for |
| --- | --- |
| `contents:read` | Checking out code, listing branches and trail changes, and finding Jenkinsfiles. Entire also requires it before it sends `ref` and trail change events. |
| `checks:write` | Reporting builds as check runs. |

### The Jenkins plugin template

Entire registers the template that Connect uses, once, and marks it templateable:

| Field | Value |
| --- | --- |
| Slug | `jenkins` |
| Webhook URL | `https://template.example/entire-webhook/` |
| Post-install URL | `https://template.example/entire-connect/callback` |
| Permissions | As in the table above |

Each connected Jenkins gets these paths under its own Jenkins URL.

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

Templates: connect each Jenkins from Entire's Jenkins plugin template.

- [x] Connect: a connect token signed by a new key, handed to Entire from the server, then a plain link to Entire, which Content Security Policy's `form-action` does not restrict
- [x] Install receipt by redirect or paste
- [x] Start from Manage Jenkins or a folder, create the credential when Entire returns, check it by listing the installation's repositories, and offer an Organization Folder
- [ ] Try Connect against a real Entire, once core's template support, the connect handles endpoint and the consent page ship
- [ ] Rotate a connected credential's key without creating a new instance

Later:

- [ ] Checks: cache each repository's API base URL briefly instead of listing the installation's repositories on every publish
- [ ] Checks: make check suite external IDs unique per Jenkins controller, so two controllers sharing an installation can't collide on job name and build number
- [ ] Checks: stop a late asynchronous "queued" status from reopening a build that is already in progress
- [ ] Webhook: cache which credentials configure which installations, instead of scanning every folder on each delivery
- [ ] Webhook: handle installation events (such as repositories added) by rescanning Organization Folders
- [ ] Webhook: check each delivery's `core_url` against trusted Cores, as Entire's docs recommend
- [ ] Webhook tests take 40 to 100 seconds; find out why and speed them up
- [ ] Discovery: offer a merge-with-target checkout for trail changes, not only the change's head
- [ ] Discovery: handle two repositories with the same `full_name` (such as a repository and a mirror) in one Organization Folder
