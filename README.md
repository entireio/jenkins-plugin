# Entire Jenkins plugin

Lets Jenkins build repositories hosted on Entire.

## Development

Tools are managed with [mise](https://mise.jdx.dev): run `mise install` first.

- `mvn hpi:run` starts a local Jenkins with the plugin loaded at http://localhost:8080/jenkins
- `mvn verify` builds the `.hpi` and runs tests and static checks
- `mvn spotless:apply` formats the code
- `mise run deps:check` compares the Jenkins baseline, BOM and parent POM with the latest releases and lists open security warnings
