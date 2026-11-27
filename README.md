# Entire Jenkins plugin

Lets Jenkins build repositories hosted on Entire using [its plugin integration points](https://docs.entire.com/guides/api/plugins/overview).

## Development

Tools are managed with [mise](https://mise.jdx.dev): run `mise install` first.

- `mvn hpi:run` starts a local Jenkins with the plugin loaded at http://localhost:8080/jenkins
- `mvn verify` builds the `.hpi` and runs tests and static checks
- `mvn spotless:apply` formats the code
- `mise run deps:check` compares the Jenkins baseline, BOM and parent POM with the latest releases and lists open security warnings

## TODO

Pilot: one private plugin per Jenkins instance, with events pushed to a public endpoint.

- [x] Credentials type: sign a JWT with the plugin's Ed25519 key, exchange it at `/plugins/{plugin}/installations/{id}/access-tokens`, cache the installation token and re-mint it before expiry
- [ ] Check installation token lifetime against long builds, including checkouts on agents
- [ ] `SCMSource` for one repository: branches, trail changes as change requests, Jenkinsfile discovery
- [ ] `SCMNavigator` for a project's repositories (Organization Folders)
- [ ] Webhook endpoint: verify signatures and turn `ref`, `trail_change` and `trail_change_gates` events into `SCMHeadEvent`s
- [ ] Report builds and stages as check runs through a checks-api `ChecksPublisher`
- [ ] Setup docs: registering the private plugin, and the permissions it needs (contents read, check runs write, deployments write)
