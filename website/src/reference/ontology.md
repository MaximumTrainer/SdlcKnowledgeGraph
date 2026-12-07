<!-- GENERATED FROM backend/src/main/resources/ontology/v1/ontology.json - DO NOT EDIT. Run `npm --prefix website run generate`. -->


# Ontology reference

Every type the graph may contain, as declared by the registry. This page describes ontology
**v1.15.0**. It is generated, so a type added to the registry appears here without
anyone writing a page for it.

## Node types

### Repository

A git repository, the anchor for most of the graph.

Identity: `host, org, name`

Answers:

- Which team owns this repository?
- What does it depend on, and what depends on it?
- Which pipelines build it and where is it deployed?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `url` | `string`, format `url` | yes | The git remote, in any form; stored canonicalised as https://host/org/name | `https://github.com/acme/payments` |
| `host` | `string` | no | Host of the remote, e.g. github.com. Derived from url | `github.com` |
| `org` | `string` | no | Owning organisation or user. Derived from url | `acme` |
| `name` | `string` | no | Repository name within its organisation. Derived from url | `payments` |
| `defaultBranch` | `string` | yes | The branch changes are merged into | `main` |
| `topics` | `string[]` | yes | Topics the forge lists for the repository; may be empty | `["billing","payments"]` |
| `codeowners` | `string[]` | yes | Owners named in its CODEOWNERS file, as written there | `["@acme/payments","@acme/platform"]` |
| `serviceId` | `string` | no | **Deprecated** since 1.3.0, use `PROVIDES`. The service it provides, as an id, from before the PROVIDES edge | `payments-api` |
| `language` | `string` | no | Its main language, as the forge detects it | `Kotlin` |
| `description` | `string` | no | The one-line description the forge shows for it | `Card payments and refunds` |
| `visibility` | `string`, one of `public`, `private`, `internal` | no | Who may read it, as the forge reports it | `private` |
| `packageNames` | `string[]` | no | Package names this repository publishes | `["@acme/payments-client"]` |
| `forkOf` | `string` | no | Key of the repository this one was forked from, where it is a fork | `github.com/upstream/payments` |
| `provider` | `string`, one of `github`, `gitlab`, `other` | no | Who assigns providerId. Derived from url on github.com and gitlab.com | `github` |
| `providerId` | `string` | no | The provider's stable id for the repository, such as GitHub's numeric repository id | `123456789` |

Example:

```json
{
  "url": "https://github.com/acme/payments",
  "defaultBranch": "main",
  "topics": [
    "billing"
  ],
  "codeowners": [
    "@acme/payments"
  ],
  "language": "Kotlin",
  "visibility": "private"
}
```

### Team

A group that owns repositories, services or infrastructure.

Identity: `name`

Answers:

- What does this team own?
- Which of its repositories changed or failed recently?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `name` | `string` | yes | The team's name as its organisation spells it, or host/org/slug from GitHub | `platform` |
| `email` | `string`, format `email` | no | An address that reaches the whole team | `platform@acme.example` |

Example:

```json
{
  "name": "platform",
  "email": "platform@acme.example"
}
```

### Service

A running logical component, which may span more than one repository.

Identity: `name`

Answers:

- Which repositories provide this service?
- What does it depend on, and who owns it?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `name` | `string` | yes | The service's name, unique across the organisation | `payments-api` |
| `description` | `string` | no | What the service does, in a sentence | `Takes card payments` |
| `tier` | `string`, one of `platinum`, `gold`, `silver`, `bronze` | no | Criticality tier, platinum the most critical | `gold` |

Example:

```json
{
  "name": "payments-api",
  "description": "Takes card payments",
  "tier": "gold"
}
```

### Pipeline

A CI/CD workflow definition.

Identity: `provider, repoKey, workflowPath`

Answers:

- Which pipelines build this repository?
- Did its last run succeed?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `provider` | `string`, one of `github-actions`, `gitlab-ci`, `azure-pipelines`, `jenkins`, `other` | yes | The CI system that runs it | `github-actions` |
| `repoKey` | `string` | no | Key of the repository holding the workflow | `github.com/acme/payments` |
| `workflowPath` | `string` | no | Path of the workflow file in that repository | `.github/workflows/ci.yml` |
| `name` | `string` | yes | The workflow's display name, or its file name | `CI` |
| `repoId` | `string` | yes | **Deprecated** since 1.3.0, use `repoKey`. Key of the repository holding the workflow, from before repoKey | `github.com/acme/payments` |
| `lastRunStatus` | `string`, one of `success`, `failure`, `cancelled`, `in_progress`, `unknown` | no | How its most recent run ended, as far as the graph was told | `success` |

Example:

```json
{
  "provider": "github-actions",
  "repoKey": "github.com/acme/payments",
  "workflowPath": ".github/workflows/ci.yml",
  "name": "CI",
  "repoId": "github.com/acme/payments",
  "lastRunStatus": "success"
}
```

### Artifact

A built, addressable output such as a container image.

Identity: `registry, name, digest`

Answers:

- Which commit and repository was this artifact built from?
- Where has it been deployed?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `registry` | `string` | no | The registry host it is published to, e.g. ghcr.io | `ghcr.io` |
| `name` | `string` | yes | Its name in the registry, without the host | `acme/payments` |
| `digest` | `string`, format `sha256` | no | Immutable content digest, preferred for identity | `sha256:7d865e959b2466918c9863afca942d0fb89d7c9ac0c99bafc3749504ded97730` |
| `version` | `string` | yes | The tag or version it was published as, or its digest | `1.4.2` |
| `commitSha` | `string` | no | The commit it was built from | `9fceb02d0ae598e95dc970b74767f19372d61af8` |
| `repoId` | `string` | no | **Deprecated** since 1.3.0, use `BUILT_FROM`. Key of the repository it was built from, from before BUILT_FROM | `github.com/acme/payments` |
| `artifactType` | `string`, one of `container-image`, `jar`, `npm-package`, `python-wheel`, `helm-chart`, `terraform-module`, `binary`, `other` | yes | What kind of artifact it is | `container-image` |
| `identityQuality` | `string`, one of `digest`, `version-only` | no | How sure its key is: digest, or version-only when it is keyed name:version for want of one. Derived | `digest` |

Example:

```json
{
  "registry": "ghcr.io",
  "name": "acme/payments",
  "digest": "sha256:7d865e959b2466918c9863afca942d0fb89d7c9ac0c99bafc3749504ded97730",
  "version": "1.4.2",
  "commitSha": "9fceb02d0ae598e95dc970b74767f19372d61af8",
  "artifactType": "container-image"
}
```

### Deployment

One event of putting an artifact into an environment.

Identity: `artifactKey, environmentKey, deployedAt`

Answers:

- What was deployed where, and when?
- Why did this deployment fail?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `artifactKey` | `string` | no | Key of the artifact that was deployed | `ghcr.io/acme/payments@sha256:7d865e959b2466918c9863afca942d0fb89d7c9ac0c99bafc3749504ded97730` |
| `environmentKey` | `string` | no | Key of the environment it was deployed to | `production` |
| `deployedAt` | `instant` | yes | When the deployment happened, in UTC | `2026-09-30T12:00:00Z` |
| `artifactId` | `string` | yes | **Deprecated** since 1.3.0, use `artifactKey`. Key of the deployed artifact, from before artifactKey | `ghcr.io/acme/payments@sha256:7d865e959b2466918c9863afca942d0fb89d7c9ac0c99bafc3749504ded97730` |
| `environmentId` | `string` | yes | **Deprecated** since 1.3.0, use `environmentKey`. Key of the target environment, from before environmentKey | `production` |
| `targetResourceKeys` | `string[]` | no | Keys of the cloud resources the deployment put the artifact on, where the pipeline reports them | `["aws:arn:aws:s3:::acme-logs"]` |
| `deployedBy` | `string` | no | Who or what started the deployment | `octocat` |
| `status` | `string`, one of `PENDING`, `IN_PROGRESS`, `SUCCESS`, `FAILED`, `ROLLED_BACK`, `CANCELLED` | yes | How the deployment ended, or that it has not yet | `SUCCESS` |
| `decisionRef` | `string` | no | Correlation id of the agent decision that led to this deployment | `3f2e1d0c-9b8a-4766-8544-332211009988` |

Example:

```json
{
  "artifactKey": "ghcr.io/acme/payments@sha256:7d865e959b2466918c9863afca942d0fb89d7c9ac0c99bafc3749504ded97730",
  "environmentKey": "production",
  "deployedAt": "2026-09-30T12:00:00Z",
  "artifactId": "ghcr.io/acme/payments@sha256:7d865e959b2466918c9863afca942d0fb89d7c9ac0c99bafc3749504ded97730",
  "environmentId": "production",
  "deployedBy": "octocat",
  "status": "SUCCESS"
}
```

### Environment

A deployment target such as staging or production.

Identity: `name`

Answers:

- What is deployed to this environment?
- What would a change reaching it affect?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `name` | `string` | yes | The environment's name; prod and production are one | `production` |
| `type` | `string`, one of `development`, `test`, `staging`, `production`, `ephemeral`, `other` | yes | What kind of environment this is | `production` |
| `tier` | `string`, one of `production`, `pre_production`, `development`, `other` | no | Criticality, for ranking impact; read as other where absent | `production` |

Example:

```json
{
  "name": "production",
  "type": "production",
  "tier": "production"
}
```

### CloudResource

An infrastructure object in AWS, Azure or GCP.

Identity: `provider, resourceId`

Answers:

- Which repository or team owns this resource?
- What would a change to it affect?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `provider` | `string`, one of `aws`, `azure`, `gcp` | yes | The cloud the resource lives in | `aws` |
| `resourceId` | `string`, format `arn` when `provider` is `aws` | no | ARN, Azure resource id or GCP asset name | `arn:aws:s3:::acme-logs` |
| `resourceType` | `string` | yes | The kind of resource, in the cloud's own terms | `s3-bucket` |
| `name` | `string` | yes | The resource's human-facing name | `acme-logs` |
| `region` | `string` | no | The region it is deployed in, where it has one | `eu-west-1` |
| `accountId` | `string` | no | The account, subscription or project that holds it | `123456789012` |
| `tags` | `string[]` | no | The resource's tags or labels as key=value, as the cloud reports them | `["repo=acme/payments"]` |
| `repoId` | `string` | no | **Deprecated** since 1.3.0, use `OWNS_RESOURCE`. Key of the owning repository, from before OWNS_RESOURCE | `github.com/acme/payments` |

Example:

```json
{
  "provider": "aws",
  "resourceId": "arn:aws:s3:::acme-logs",
  "resourceType": "s3-bucket",
  "name": "acme-logs",
  "region": "eu-west-1",
  "accountId": "123456789012"
}
```

### ConfigurationItem

A configuration item from a service management system such as ServiceNow.

Identity: `sourceSystem, instance, sysId`

Answers:

- Which repository or service does this CI correspond to?
- Who supports it, and how critical is it?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `sourceSystem` | `string`, one of `servicenow`, `jsm` | yes | The service-management tool it was read from | `servicenow` |
| `instance` | `string` | yes | Instance of that tool the CI belongs to | `acme.service-now.com` |
| `sysId` | `string` | yes | Identifier of the CI in the source system | `3a7f1c2e1b2f4410a1b2c3d4e5f60718` |
| `ciName` | `string` | yes | The CI's name as the CMDB shows it | `payments-api` |
| `ciClass` | `string` | no | The CMDB class of the CI, e.g. cmdb_ci_service | `cmdb_ci_service` |
| `serviceId` | `string` | no | **Deprecated** since 1.3.0, use `RELATES_TO_CI`. The service it corresponds to, from before RELATES_TO_CI | `payments-api` |
| `operationalStatus` | `string` | no | As the CMDB reports it, e.g. Operational or Retired | `Operational` |
| `environment` | `string` | no | The environment the CMDB places it in, as written there | `Production` |
| `businessCriticality` | `string` | no | As the CMDB reports it, e.g. 1 - most critical | `1 - most critical` |
| `ownerGroup` | `string` | no | The group the CMDB names as its owner | `Payments Engineering` |
| `supportGroup` | `string` | no | The group that answers for it when it breaks | `Payments Support` |
| `number` | `string` | no | The human-facing identifier, where the CI has one | `CI0012345` |

Example:

```json
{
  "sourceSystem": "servicenow",
  "instance": "acme.service-now.com",
  "sysId": "3a7f1c2e1b2f4410a1b2c3d4e5f60718",
  "ciName": "payments-api",
  "ciClass": "cmdb_ci_service",
  "operationalStatus": "Operational",
  "supportGroup": "Payments Support"
}
```

### ChangeRequest

A change as a service-management tool records it, with its approval and window.

Identity: `sourceSystem, instance, sysId`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `sourceSystem` | `string`, one of `servicenow`, `jsm` | yes | The service-management tool it was read from | `servicenow` |
| `instance` | `string` | yes | Instance of that tool the change belongs to | `acme.service-now.com` |
| `sysId` | `string` | yes | Identifier of the change in the source system | `9d3c2b1a0f9e8d7c6b5a493827160514` |
| `number` | `string` | yes | The human-facing identifier, e.g. CHG0001 | `CHG0001234` |
| `shortDescription` | `string` | no | The change's one-line summary | `Upgrade the payments database` |
| `state` | `string` | no | As the tool reports it, e.g. Implement or Closed | `Implement` |
| `changeType` | `string`, one of `standard`, `normal`, `emergency` | no | How the change is governed: pre-approved, assessed or urgent | `normal` |
| `risk` | `string` | no | The risk the tool assessed for it, as written there | `Moderate` |
| `startDate` | `instant` | no | Start of the planned window | `2026-09-30T22:00:00Z` |
| `endDate` | `instant` | no | End of the planned window | `2026-09-30T23:00:00Z` |
| `closeCode` | `string` | no | How the change was closed, as the tool reports it | `Successful` |
| `requestedBy` | `string` | no | Who asked for the change, as the tool names them | `Ada Lovelace` |
| `assignmentGroup` | `string` | no | The group assigned to carry out the change | `Payments Engineering` |

Example:

```json
{
  "sourceSystem": "servicenow",
  "instance": "acme.service-now.com",
  "sysId": "9d3c2b1a0f9e8d7c6b5a493827160514",
  "number": "CHG0001234",
  "shortDescription": "Upgrade the payments database",
  "state": "Implement",
  "changeType": "normal",
  "startDate": "2026-09-30T22:00:00Z",
  "endDate": "2026-09-30T23:00:00Z"
}
```

### Incident

An operational failure as a service-management tool records it.

Identity: `sourceSystem, instance, sysId`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `sourceSystem` | `string`, one of `servicenow`, `jsm` | yes | The service-management tool it was read from | `servicenow` |
| `instance` | `string` | yes | Instance of that tool the incident belongs to | `acme.service-now.com` |
| `sysId` | `string` | yes | Identifier of the incident in the source system | `1f2e3d4c5b6a79880716253443526170` |
| `number` | `string` | yes | The human-facing identifier, e.g. INC0001 | `INC0012345` |
| `shortDescription` | `string` | no | The incident's one-line summary | `Card payments failing` |
| `state` | `string` | no | As the tool reports it, e.g. In Progress or Resolved | `In Progress` |
| `priority` | `string` | no | The priority the tool gives it, as written there | `1 - Critical` |
| `severity` | `string` | no | The severity the tool gives it, as written there | `1 - High` |
| `openedAt` | `instant` | no | When the incident was opened | `2026-09-30T12:05:00Z` |
| `resolvedAt` | `instant` | no | When the incident was resolved, if it has been | `2026-09-30T13:40:00Z` |
| `closeCode` | `string` | no | How the incident was closed, as the tool reports it | `Solved (Permanently)` |
| `assignmentGroup` | `string` | no | The group assigned to resolve the incident | `Payments Support` |
| `decisionRef` | `string` | no | Correlation id of the agent decision the incident is attributed to, from a custom field | `3f2e1d0c-9b8a-4766-8544-332211009988` |

Example:

```json
{
  "sourceSystem": "servicenow",
  "instance": "acme.service-now.com",
  "sysId": "1f2e3d4c5b6a79880716253443526170",
  "number": "INC0012345",
  "shortDescription": "Card payments failing",
  "priority": "1 - Critical",
  "openedAt": "2026-09-30T12:05:00Z"
}
```

### Library

A third-party package a repository depends on, as its ecosystem names it.

Identity: `ecosystem, name`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `ecosystem` | `string`, one of `npm`, `maven`, `pypi`, `go` | yes | The package ecosystem; Gradle dependencies are maven | `npm` |
| `name` | `string` | yes | The package name as the manifest spells it | `vue` |
| `description` | `string` | no | What the package does, in a sentence | `The progressive JavaScript framework` |

Example:

```json
{
  "ecosystem": "npm",
  "name": "vue"
}
```

### IacFile

An infrastructure-as-code file, and the resources it names.

Identity: `repoKey, path`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `repoKey` | `string` | yes | Key of the repository holding the file | `github.com/acme/payments` |
| `path` | `string` | yes | Path within the default branch | `infra/db.tf` |
| `format` | `string`, one of `terraform`, `cdk`, `bicep`, `cloudformation` | yes | The infrastructure-as-code language of the file | `terraform` |
| `resourceRefs` | `string[]` | no | Identifiers the file names literally, for the link engine to match on | `["arn:aws:rds:eu-west-1:123456789012:db:payments"]` |

Example:

```json
{
  "repoKey": "github.com/acme/payments",
  "path": "infra/db.tf",
  "format": "terraform",
  "resourceRefs": [
    "arn:aws:rds:eu-west-1:123456789012:db:payments"
  ]
}
```

### Change

A commit range or merge in a repository, identified there by its head sha.

Identity: `repositoryKey, sha`

Answers:

- Where is this change live?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `repositoryKey` | `string` | yes | Key of the repository the change was made in, e.g. github.com/acme/payments | `github.com/acme/payments` |
| `sha` | `string` | yes | The commit the change ends at, stored in lower case | `9fceb02d0ae598e95dc970b74767f19372d61af8` |
| `baseSha` | `string` | no | The commit the change starts from, for a range | `a1b2c3d4e5f60718293a4b5c6d7e8f9012345678` |
| `title` | `string` | no | The change's summary, such as its commit subject | `Retry the payment webhook` |
| `author` | `string` | no | Who made the change, as the forge names them | `octocat` |
| `committedAt` | `instant` | yes | When the change was committed | `2026-09-30T10:00:00Z` |
| `url` | `string`, format `url` | no | Where the change can be read, e.g. the commit or compare page | `https://github.com/acme/payments/commit/9fceb02d0ae598e95dc970b74767f19372d61af8` |

Example:

```json
{
  "repositoryKey": "github.com/acme/payments",
  "sha": "9fceb02d0ae598e95dc970b74767f19372d61af8",
  "title": "Retry the payment webhook",
  "author": "octocat",
  "committedAt": "2026-09-30T10:00:00Z",
  "url": "https://github.com/acme/payments/commit/9fceb02d0ae598e95dc970b74767f19372d61af8"
}
```

### PullRequest

A proposal to merge a change into a repository, as the forge records it.

Identity: `repositoryKey, number`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `repositoryKey` | `string` | yes | Key of the repository the pull request targets | `github.com/acme/payments` |
| `number` | `int` | yes | The forge's number for it within the repository | `42` |
| `url` | `string`, format `url` | yes | Where the pull request can be read on the forge | `https://github.com/acme/payments/pull/42` |
| `title` | `string` | no | The pull request's title | `Retry the payment webhook` |
| `state` | `string`, one of `open`, `merged`, `closed` | no | Whether it is open, merged or closed unmerged | `merged` |
| `mergedAt` | `instant` | no | When it was merged, if it has been | `2026-09-30T11:00:00Z` |
| `branch` | `string` | no | The head branch, e.g. chorus/CH-42-retry-webhook | `chorus/CH-42-retry-webhook` |
| `decisionRef` | `string` | no | Correlation id of the agent decision that opened it, from an Sdlc-Decision line in its body | `3f2e1d0c-9b8a-4766-8544-332211009988` |

Example:

```json
{
  "repositoryKey": "github.com/acme/payments",
  "number": 42,
  "url": "https://github.com/acme/payments/pull/42",
  "title": "Retry the payment webhook",
  "state": "merged",
  "mergedAt": "2026-09-30T11:00:00Z",
  "branch": "chorus/CH-42-retry-webhook"
}
```

### ExternalWorkItem

A task, ticket or issue in the system that owns it, referred to by its URI.

Identity: `uri`

Answers:

- Where is this work item live?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `uri` | `string` | yes | e.g. chorus://task/01J... or https://acme.atlassian.net/browse/PAY-42 | `https://acme.atlassian.net/browse/PAY-42` |
| `system` | `string`, one of `chorus`, `jira`, `linear`, `github`, `other` | yes | The system that owns the work item | `jira` |
| `externalKey` | `string` | no | Its human-facing identifier there, e.g. CH-42 | `PAY-42` |
| `title` | `string` | no | The work item's title in the owning system | `Retry the payment webhook` |

Example:

```json
{
  "uri": "https://acme.atlassian.net/browse/PAY-42",
  "system": "jira",
  "externalKey": "PAY-42",
  "title": "Retry the payment webhook"
}
```

### Ontology

Records which ontology version the graph was built with.

Identity: `version`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `version` | `string`, format `semver` | yes | The ontology version, as version.yaml declares it | `1.4.0` |
| `loadedAt` | `instant` | no | When a build first recorded this version | `2026-09-30T12:00:00Z` |

Example:

```json
{
  "version": "1.4.0",
  "loadedAt": "2026-09-30T12:00:00Z"
}
```

### SyncRun

One execution of a connector, for auditing what a sync changed.

Identity: `id`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `id` | `string` | yes | The run's id, stamped on the provenance of what it wrote | `0b9f4d1e-6c1a-4b8e-9f2a-3c5d7e9f1a2b` |
| `connector` | `string` | yes | The connector that ran, by its registered name | `github` |
| `sourceSystem` | `string` | no | What this run stamped on the provenance of everything it wrote | `github` |
| `mode` | `string`, one of `FULL`, `INCREMENTAL`, `WEBHOOK` | no | Whether it read everything, what changed, or one delivery | `INCREMENTAL` |
| `sourceId` | `string` | no | The source system's id for the delivery that caused this run | `72d3162e-cc78-11e3-81ab-4c9367dc0958` |
| `startedAt` | `instant` | no | When the run started | `2026-09-30T12:00:00Z` |
| `finishedAt` | `instant` | no | When the run finished, if it has | `2026-09-30T12:01:30Z` |
| `status` | `string`, one of `RUNNING`, `SUCCESS`, `PARTIAL`, `FAILED` | no | Whether the run is going, worked, partly worked or failed | `SUCCESS` |
| `nodesUpserted` | `int` | no | Nodes the run created or updated | `42` |
| `edgesUpserted` | `int` | no | Edges the run created or updated | `57` |
| `tombstones` | `int` | no | Facts this run closed because the source stopped reporting them | `0` |
| `written` | `int` | no | Nodes and edges the run created or changed | `12` |
| `unchanged` | `int` | no | Nodes and edges the run stated again exactly as the graph held them | `87` |
| `failed` | `int` | no | Items the run could not read or write: each one its connector named, each page | `1` |
| `connectorVersion` | `string` | no | Version of the connector that ran, as its descriptor declares it | `2.0.0` |
| `watermark` | `instant` | no | Where the next incremental run should start | `2026-09-30T12:00:00Z` |
| `error` | `string` | no | Why the run failed or partly failed, where it did | `GitHub returned 502 for acme/payments` |

Example:

```json
{
  "id": "0b9f4d1e-6c1a-4b8e-9f2a-3c5d7e9f1a2b",
  "connector": "github",
  "sourceSystem": "github",
  "mode": "INCREMENTAL",
  "startedAt": "2026-09-30T12:00:00Z",
  "finishedAt": "2026-09-30T12:01:30Z",
  "status": "SUCCESS",
  "nodesUpserted": 42,
  "edgesUpserted": 57,
  "tombstones": 0
}
```

### ConnectorState

What the graph remembers about a connector between runs.

Identity: `connector`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `connector` | `string` | yes | The connector this state belongs to | `github` |
| `watermark` | `instant` | no | Reported by the last successful run | `2026-09-30T12:00:00Z` |
| `lastRunId` | `string` | no | The last scheduled or manual run to finish, whatever its status | `0b9f4d1e-6c1a-4b8e-9f2a-3c5d7e9f1a2b` |
| `lastStatus` | `string`, one of `SUCCESS`, `PARTIAL`, `FAILED` | no | That run's status; the same as lastRunStatus, kept for states written before it | `SUCCESS` |
| `lastRunStatus` | `string`, one of `SUCCESS`, `PARTIAL`, `FAILED` | no | How the last run to finish ended | `SUCCESS` |
| `lastFinishedAt` | `instant` | no | When the last run to finish finished | `2026-09-30T12:01:30Z` |
| `lastSuccessAt` | `instant` | no | When the last successful run finished | `2026-09-30T12:01:30Z` |
| `consecutiveFailures` | `int` | no | Runs that ended PARTIAL or FAILED since the last SUCCESS | `0` |

Example:

```json
{
  "connector": "github",
  "watermark": "2026-09-30T12:00:00Z",
  "lastRunId": "0b9f4d1e-6c1a-4b8e-9f2a-3c5d7e9f1a2b",
  "lastStatus": "SUCCESS",
  "lastRunStatus": "SUCCESS",
  "lastFinishedAt": "2026-09-30T12:01:30Z",
  "lastSuccessAt": "2026-09-30T12:01:30Z",
  "consecutiveFailures": 0
}
```

### NodeVersion

The values a node held for an interval before they were replaced.

Identity: `versionOf, since`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `versionOf` | `string` | yes | The id of the node these values belonged to | `Repository:github.com/acme/payments` |
| `since` | `instant` | yes | When the node began to hold these values | `2026-01-01T00:00:00Z` |
| `until` | `instant` | yes | When a write replaced them, or the node was retired | `2026-02-01T00:00:00Z` |
| `retired` | `boolean` | no | True when the values ended because the node was retired rather than changed | `false` |
| `retiredReason` | `string`, one of `source-deleted`, `source-retired`, `missing-from-sync`, `manual`, `merged`, `superseded` | no | Why the node was retired, where it was | `missing-from-sync` |

Example:

```json
{
  "versionOf": "Repository:github.com/acme/payments",
  "since": "2026-01-01T00:00:00Z",
  "until": "2026-02-01T00:00:00Z",
  "retired": false
}
```

### OntologyMigration

A versioned migration of the graph's data, and when it was applied.

Identity: `version`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `version` | `string`, format `semver` | yes | The ontology version the migration brings the graph to | `1.4.0` |
| `name` | `string` | yes | The migration's name, from its file name | `rename_ci_legacy_name` |
| `checksum` | `string` | yes | SHA-256 of the file that was applied | `9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08` |
| `appliedAt` | `instant` | yes | When it was applied or recorded | `2026-09-30T12:00:00Z` |
| `durationMs` | `int` | no | How long it took to run, in milliseconds | `12` |
| `baseline` | `boolean` | no | True when recorded without running, because the graph never needed it | `false` |

Example:

```json
{
  "version": "1.4.0",
  "name": "rename_ci_legacy_name",
  "checksum": "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
  "appliedAt": "2026-09-30T12:00:00Z",
  "durationMs": 12,
  "baseline": false
}
```

### ServicePrincipal

A connector or agent registered as a principal of its own, owned by a team.

Identity: `name`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `name` | `string` | yes | The client id its tokens carry (azp, or client_id) | `payments-deployer` |
| `ownedBy` | `string` | yes | Key of the Team that answers for it; recorded on its writes as onBehalfOfTeam | `platform` |
| `description` | `string` | no | What the principal is for, in a sentence | `Reports deployments of the payments service` |
| `kind` | `string`, one of `service`, `agent` | no | Whether the principal is a connector (service) or acts on its own judgement (agent) | `agent` |

Example:

```json
{
  "name": "payments-deployer",
  "ownedBy": "platform",
  "description": "Reports deployments of the payments service"
}
```

### ChangeEvent

One change to the graph, in the order the changes were committed.

Identity: `sequence`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `sequence` | `int` | yes | Its place in the log: gap-free, ever-increasing, the cursor a reader resumes from | `42` |
| `occurredAt` | `instant` | yes | When the change was committed | `2026-12-01T10:00:00Z` |
| `op` | `string` | yes | What the change did, such as node.updated or edge.created | `node.updated` |
| `targetType` | `string` | yes | The type of the node changed, or of a relationship's from end | `Repository` |
| `targetKey` | `string` | yes | The key of the node changed, or of a relationship's from end | `github.com/acme/payments` |
| `edgeType` | `string` | no | The relationship's type, for a change to one | `OWNED_BY` |
| `edgeFromId` | `string` | no | The id of the relationship's from end, for a change to one | `Repository:github.com/acme/payments` |
| `edgeToId` | `string` | no | The id of the relationship's to end, for a change to one | `Team:platform` |
| `changedProperties` | `string[]` | yes | The names of the properties that changed; never their values | `["description"]` |
| `subjectId` | `string` | yes | Who made the change: a user, a service principal, or system | `dan` |
| `subjectKind` | `string`, one of `user`, `service`, `agent`, `system` | yes | What kind of subject made the change | `user` |
| `sourceSystem` | `string` | no | The source system the write stated | `github` |
| `syncRunId` | `string` | no | The sync run that made the change, where one did | `0b9f4d1e-6c1a-4b8e-9f2a-3c5d7e9f1a2b` |
| `eventId` | `string` | no | A derived event's id: the hex sha256 of its kind, work item URI, change sha and deployment id, so the feed keeps one | `4f9e8a0c1b2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f708192a3b4c5d6e7f8091a2b` |
| `workItemUri` | `string` | no | The URI of the work item a work_item event is about | `chorus://task/01JABC` |
| `changeSha` | `string` | no | The sha of the change that carried the work item in or out | `a1b2c3` |
| `deploymentId` | `string` | no | The id of the deployment that caused a derived event | `Deployment:acme/payments:1.4.0#production#1789297200` |
| `environmentKey` | `string` | no | The key of the environment the deployment was to | `production` |
| `environmentTier` | `string`, one of `production`, `pre_production`, `development`, `other` | no | That environment's tier, other where it has none | `production` |
| `status` | `string` | no | How the deployment that caused a derived event ended | `SUCCESS` |
| `deployedAt` | `instant` | no | When the deployment that caused a derived event happened | `2026-09-13T11:00:00Z` |
| `workItems` | `string[]` | no | For deployment.failed, the URIs of the work items the deployment would have made live | `["chorus://task/01JABC"]` |
| `lineage` | `string`, one of `known`, `unknown` | no | Whether the deployment's artifact says which changes it contains | `known` |
| `sourceId` | `string` | no | The deployment's identifier in the system that reported it, such as its run URL | `https://github.com/acme/payments/actions/runs/7` |
| `causedBy` | `int` | no | The sequence of the last write of the deployment that derivation had read when it derived the event | `41` |

Example:

```json
{
  "sequence": 42,
  "occurredAt": "2026-12-01T10:00:00Z",
  "op": "node.updated",
  "targetType": "Repository",
  "targetKey": "github.com/acme/payments",
  "changedProperties": [
    "description"
  ],
  "subjectId": "dan",
  "subjectKind": "user",
  "sourceSystem": "manual"
}
```

### Subscription

A webhook the change feed is delivered to, filtered and signed, from a cursor.

Identity: `id`

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `id` | `string` | yes | The subscription's id, as its API names it | `6f1c3a52-6c55-4cf4-9b8b-2b3a1c9e8d10` |
| `name` | `string` | yes | What its creator calls it | `ops-hook` |
| `url` | `string`, format `url` | yes | Where batches are posted: https, and never inside the network | `https://hooks.example.com/sdlc` |
| `enabled` | `boolean` | yes | False once it is dead-lettered or its owner may no longer act | `true` |
| `createdBy` | `string` | yes | The subject that created it, and that its batches are read as | `ops` |
| `createdAt` | `instant` | yes | When its creator subscribed it to the feed | `2026-12-01T09:00:00Z` |
| `lastDeliveredSequence` | `int` | yes | The sequence of the last event delivered, or passed over by its filters | `12` |
| `failures` | `int` | no | Attempts that have failed in a row since the last delivery | `0` |
| `deadLetteredAt` | `instant` | no | When it was given up on after its last allowed attempt | `2026-12-01T12:00:00Z` |
| `nextAttemptAt` | `instant` | no | When a failed batch is next tried, on the backoff schedule | `2026-12-01T09:05:05Z` |
| `types` | `string[]` | no | The node types it follows; an edge touching one is followed too | `["Repository"]` |
| `edgeTypes` | `string[]` | no | The relationship types it follows | `["DEPENDS_ON"]` |
| `keyPrefix` | `string` | no | The key prefix a followed node or relationship end has | `github.com/acme/` |
| `nodeId` | `string` | no | The node whose neighbourhood it follows | `Service:payments-api` |
| `depth` | `int` | no | How many hops out from nodeId it follows, 1 or 2 | `1` |
| `ops` | `string[]` | no | The kinds of event it follows; family.* follows a family | `["work_item.live"]` |
| `environmentTiers` | `string[]` | no | The environment tiers whose derived events it follows | `["production"]` |

Example:

```json
{
  "id": "6f1c3a52-6c55-4cf4-9b8b-2b3a1c9e8d10",
  "name": "ops-hook",
  "url": "https://hooks.example.com/sdlc",
  "enabled": true,
  "createdBy": "ops",
  "createdAt": "2026-12-01T09:00:00Z",
  "lastDeliveredSequence": 12,
  "failures": 0
}
```

### Proposal

A node or relationship proposed by an agent, waiting for a person to accept or reject it.

Identity: `id`

Answers:

- What has an agent proposed that nobody has decided yet?
- Which proposals were rejected, by whom, and why?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `id` | `string` | yes | The proposal's id, as its API names it | `2b7c9e4a-0d1f-4a3b-8c5e-6f7a8b9c0d1e` |
| `kind` | `string`, one of `node`, `edge` | yes | Whether it proposes a node or a relationship | `edge` |
| `type` | `string` | yes | The node or relationship type it proposes | `DEPENDS_ON` |
| `payload` | `string` | yes | The proposed fact as JSON: its type, properties, ends and whether it creates or updates | `{"type":"Team","props":{"name":"payments"},"op":"create"}` |
| `status` | `string`, one of `pending`, `accepted`, `rejected`, `superseded` | yes | Where the proposal stands: waiting, decided, or replaced by a later proposal | `pending` |
| `targetKey` | `string` | yes | What it is about: a node's id, or a relationship's type and the ids of its ends | `DEPENDS_ON:Repository:github.com/acme/payments>Repository:github.com/acme/shared-lib` |
| `proposedBy` | `string` | yes | The id of the subject that proposed it | `copilot` |
| `proposedByKind` | `string`, one of `user`, `service`, `agent` | yes | What kind of subject proposed it | `agent` |
| `confidence` | `float` | yes | How sure the proposer was, from 0 up to but not including 1 | `0.9` |
| `rationale` | `string` | no | Why the proposer believes it, in its own words | `declared in build.gradle.kts line 42` |
| `evidence` | `string[]` | no | Where the proposer found it: files, lines or links a curator can check | `["build.gradle.kts:42"]` |
| `warnings` | `string[]` | no | What the graph lacked when it was proposed, such as an end not yet written | `["toId not found"]` |
| `createdAt` | `instant` | yes | When it was proposed, the order the queue is read in | `2026-12-01T10:00:00Z` |
| `decidedAt` | `instant` | no | When it was accepted or rejected | `2026-12-02T10:00:00Z` |
| `decidedBy` | `string` | no | Who accepted or rejected it, or auto where the auto-accept policy did | `alice` |
| `reason` | `string` | no | Why it was rejected, which the proposer is told if it proposes the same again | `the manifest says api` |
| `supersedes` | `string` | no | The id of the rejected proposal this one reopens with new evidence | `9a8b7c6d-5e4f-3a2b-1c0d-ef0123456789` |
| `decisionRef` | `string` | no | Correlation id of the agent decision that made the proposal, linked to its outcome when decided | `3f2e1d0c-9b8a-4766-8544-332211009988` |

Example:

```json
{
  "id": "2b7c9e4a-0d1f-4a3b-8c5e-6f7a8b9c0d1e",
  "kind": "edge",
  "type": "DEPENDS_ON",
  "payload": "{\"type\":\"DEPENDS_ON\",\"props\":{\"kind\":\"library\"},\"fromId\":\"Repository:github.com/acme/payments\",\"toId\":\"Repository:github.com/acme/shared-lib\",\"op\":\"create\"}",
  "status": "pending",
  "targetKey": "DEPENDS_ON:Repository:github.com/acme/payments>Repository:github.com/acme/shared-lib",
  "proposedBy": "copilot",
  "proposedByKind": "agent",
  "confidence": 0.9,
  "createdAt": "2026-12-01T10:00:00Z"
}
```

### AgentRun

One invocation of an agent or service, recorded so what it did can be traced.

Identity: `id`

Answers:

- What have agents done to this repository, and when?
- Which runs were left open and abandoned?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `id` | `string` | yes | The run's id, as its API names it | `7d2c1f0e-1b2a-4c3d-8e9f-0a1b2c3d4e5f` |
| `agentId` | `string` | yes | The registered agent or service that started it | `copilot` |
| `agentKind` | `string`, one of `agent`, `service` | yes | Whether an agent or a service started it | `agent` |
| `actorId` | `string` | no | The subject the request was authenticated as | `copilot` |
| `onBehalfOf` | `string` | no | The person the agent acted for, where the token delegates | `alice` |
| `goal` | `string` | yes | What the run set out to do, in the agent's words, at most 1000 characters | `bump shared-lib in payments` |
| `host` | `string` | yes | Where the agent ran, such as github-actions or claude-desktop | `github-actions` |
| `externalRef` | `string`, format `url` | no | Where the run itself can be read, such as a workflow run | `https://github.com/acme/payments/actions/runs/1` |
| `status` | `string`, one of `running`, `succeeded`, `failed`, `abandoned` | yes | Whether the run is going on, finished well or badly, or was abandoned | `running` |
| `startedAt` | `instant` | yes | When the run was started | `2026-12-01T10:00:00Z` |
| `finishedAt` | `instant` | no | When the run was finished, or abandoned | `2026-12-01T10:30:00Z` |
| `queryCount` | `int` | yes | How many queries the run made that were captured | `2` |
| `decisionCount` | `int` | yes | How many decisions the run recorded | `1` |
| `consulted` | `string` | no | The node ids the run's queries answered, most recent last, as JSON | `[{"nodeId":"Team:payments-team","query":"whoOwns"}]` |

Example:

```json
{
  "id": "7d2c1f0e-1b2a-4c3d-8e9f-0a1b2c3d4e5f",
  "agentId": "copilot",
  "agentKind": "agent",
  "goal": "bump shared-lib in payments",
  "host": "github-actions",
  "status": "running",
  "startedAt": "2026-12-01T10:00:00Z",
  "queryCount": 2,
  "decisionCount": 1
}
```

### Decision

One action an agent took, or deliberately declined, inside a run.

Identity: `id`

Answers:

- Which facts did the agent rely on, and how sure was the graph of them then?
- What came of the decision?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `id` | `string` | yes | The decision's id, as its API names it | `9a8b7c6d-5e4f-4a3b-8c1d-0e9f8a7b6c5d` |
| `runId` | `string` | yes | The run the decision was made in | `7d2c1f0e-1b2a-4c3d-8e9f-0a1b2c3d4e5f` |
| `agentId` | `string` | yes | The agent or service that made the decision | `copilot` |
| `kind` | `string`, one of `act`, `abstain`, `propose`, `escalate` | yes | Whether it acted, abstained, proposed a fact or escalated to a person | `act` |
| `action` | `string` | yes | What it did or declined, such as open-pr or no-change, at most 200 characters | `open-pr` |
| `target` | `string` | yes | The id of the node the decision acted on | `Repository:github.com/acme/payments` |
| `rationale` | `string` | yes | Why, in a summary the agent chose to give, at most 2000 characters | `1 dependent, confidence 0.95` |
| `riskAssessment` | `string` | no | The blast radius and confidences the agent weighed, as JSON | `{"blastRadiusNodes":2,"maxConfidence":0.95}` |
| `citedEdges` | `string` | no | The relationships it cited, as JSON, since an edge cannot be cited by an edge | `[{"type":"DEPENDS_ON","fromId":"Repository:github.com/acme/payments","toId":"Repository:github.com/acme/shared-lib"}]` |
| `decidedAt` | `instant` | yes | When the decision was recorded | `2026-12-01T10:05:00Z` |
| `decisionRef` | `string` | yes | The correlation id an outcome names it by, as an Sdlc-Decision trailer | `3f2e1d0c-9b8a-4766-8544-332211009988` |

Example:

```json
{
  "id": "9a8b7c6d-5e4f-4a3b-8c1d-0e9f8a7b6c5d",
  "runId": "7d2c1f0e-1b2a-4c3d-8e9f-0a1b2c3d4e5f",
  "agentId": "copilot",
  "kind": "act",
  "action": "open-pr",
  "target": "Repository:github.com/acme/payments",
  "rationale": "1 dependent, confidence 0.95",
  "decidedAt": "2026-12-01T10:05:00Z",
  "decisionRef": "3f2e1d0c-9b8a-4766-8544-332211009988"
}
```

### EvalRun

One published run of the answer-quality harness, scored against the golden questions.

Identity: `id`

Answers:

- How well does the graph answer agents' questions at this build?
- Which query type got worse, and since when?

| Property | Type | Required | Description | Example |
| --- | --- | --- | --- | --- |
| `id` | `string` | yes | The run's id, as the eval API names it | `0f3c2b1a-9d8e-4f7a-8b6c-5d4e3f2a1b0c` |
| `runAt` | `instant` | yes | When the harness ran the golden questions | `2026-12-01T10:00:00Z` |
| `gitSha` | `string` | yes | The commit the harness evaluated | `9fceb02d0ae598e95dc970b74767f19372d61af8` |
| `ontologyVersion` | `string`, format `semver` | yes | The ontology version the evaluated build shipped | `1.15.0` |
| `policyRevision` | `string` | yes | The authorisation policy revision the evaluated build shipped | `sdlc-authz-1.4.0` |
| `passed` | `boolean` | yes | Whether every question and query type met its threshold and nothing regressed | `true` |
| `overall` | `string` | yes | The macro-averaged scores over every question, by metric, as JSON | `{"precision":1.0,"recall":1.0,"f1":1.0}` |
| `byType` | `string` | yes | The macro-averaged scores of each persisted query, by metric, as JSON | `{"blastRadius":{"precision":1.0,"recall":1.0}}` |
| `report` | `string` | yes | The whole report the harness wrote, every question with what it missed, as JSON | `{"passed":true}` |

Example:

```json
{
  "id": "0f3c2b1a-9d8e-4f7a-8b6c-5d4e3f2a1b0c",
  "runAt": "2026-12-01T10:00:00Z",
  "gitSha": "9fceb02d0ae598e95dc970b74767f19372d61af8",
  "ontologyVersion": "1.15.0",
  "policyRevision": "sdlc-authz-1.4.0",
  "passed": true,
  "overall": "{\"precision\":1.0,\"recall\":1.0,\"f1\":1.0}",
  "byType": "{\"blastRadius\":{\"precision\":1.0,\"recall\":1.0}}",
  "report": "{\"passed\":true}"
}
```

## Relationship types

An edge is stored once and read in both directions: the inverse is a traversal name, not a
second relationship.

| Type | From | To | Inverse | Description |
| --- | --- | --- | --- | --- |
| `OWNED_BY` | Repository, Service, CloudResource | Team | `OWNS` | Ownership of a repository, service or cloud resource by a team. |
| `OWNS_RESOURCE` | Repository, Service | CloudResource | `OWNED_BY_REPO` | A repository or service is responsible for a piece of infrastructure. |
| `CANDIDATE_LINK` | CloudResource | Repository | `MAY_OWN` | A link rule proposes a repository as the owner, too weakly to say so. |
| `DEPENDS_ON` | Repository, Service, ConfigurationItem | Repository, Service, Library, ConfigurationItem, CloudResource | `DEPENDED_ON_BY` | A dependency between repositories, services or third-party libraries, or on a data store. |
| `CONTAINS_IAC` | Repository | IacFile | `IAC_IN` | A repository holds an infrastructure-as-code file. |
| `HAS_PIPELINE` | Repository | Pipeline | `PIPELINE_OF` | A repository defines a CI/CD pipeline. |
| `RELATES_TO_CI` | Repository, Service | ConfigurationItem | `CI_OF` | A repository or service corresponds to a configuration item in service management. |
| `AFFECTS` | ChangeRequest, Incident | ConfigurationItem, Service, Repository | `AFFECTED_BY` | A change or an incident concerns a configuration item, service or repository. |
| `CAUSED_BY` | Incident | ChangeRequest, Deployment | `CAUSED` | An incident is attributed to a change. |
| `BUILT_FROM` | Artifact | Repository | `BUILDS` | An artifact was built from a repository at a particular commit. |
| `DEPLOYED_TO` | Artifact | Deployment | `DEPLOYMENT_OF` | An artifact was the subject of a deployment. |
| `TO_ENVIRONMENT` | Deployment | Environment | `HOSTS` | A deployment targeted an environment. |
| `PROVIDES` | Repository | Service | `PROVIDED_BY` | A repository provides a running service. |
| `INTRODUCED_IN` | Change | Repository | `HAS_CHANGE` | A change was made in a repository. |
| `MERGES` | PullRequest | Change | `MERGED_BY` | A pull request merged a change. |
| `CONTAINS` | Artifact | Change | `CONTAINED_IN` | An artifact was built with a change in it. |
| `IMPLEMENTS` | Change | ExternalWorkItem | `IMPLEMENTED_BY` | A change implements a work item in the system that owns it. |
| `TRACKED_IN` | ExternalWorkItem | Team | `TRACKS` | A work item is tracked by a team. |
| `PRODUCED` | SyncRun | Repository, Team, Service, Pipeline, Artifact, Deployment, Environment, CloudResource, ConfigurationItem, Library, IacFile, ChangeRequest, Incident, Change, PullRequest, ExternalWorkItem | `PRODUCED_BY` | A sync run asserted this node. |
| `PROPOSED_BY` | Repository, Team, Service, Pipeline, Artifact, Deployment, Environment, CloudResource, ConfigurationItem, Library, IacFile, ChangeRequest, Incident, Change, PullRequest, ExternalWorkItem | Proposal | `PROPOSED` | A node was written by accepting this proposal. |
| `SUPERSEDES` | Proposal | Proposal | `SUPERSEDED_BY` | A proposal reopens a rejected proposal of the same fact with new evidence. |
| `HAS_DECISION` | AgentRun | Decision | `DECISION_OF` | A run recorded this decision. |
| `CITES` | Decision | Repository, Team, Service, Pipeline, Artifact, Deployment, Environment, CloudResource, ConfigurationItem, Library, IacFile, ChangeRequest, Incident, Change, PullRequest, ExternalWorkItem | `CITED_BY` | A decision relied on this fact, as the graph held it when the decision was recorded. |
| `ACTED_ON` | Decision | Repository, Team, Service, Pipeline, Artifact, Deployment, Environment, CloudResource, ConfigurationItem, Library, IacFile, ChangeRequest, Incident, Change, PullRequest, ExternalWorkItem | `ACTED_ON_BY` | A decision acted on, or declined to act on, this node. |
| `OUTCOME_OF` | Deployment, PullRequest, Incident, Proposal | Decision | `HAS_OUTCOME` | What came of an agent's decision, linked by the correlation id it named. |

### Relationship properties

| Type | Property | Value | Required | Description | Example |
| --- | --- | --- | --- | --- | --- |
| `OWNED_BY` | `pathPatterns` | `string[]` | no | CODEOWNERS patterns the owner was named against, where ownership came from a file | `["*","/docs/"]` |
| `OWNS_RESOURCE` | `rule` | `string`, one of `manual`, `tag`, `deployment`, `iac`, `naming` | no | What the ownership rests on: stated by hand, or the link rule that proposed it | `tag` |
| `OWNS_RESOURCE` | `evidence` | `string[]` | no | What the rule found, as key=value entries, so the ownership can be explained | `["tag=repo"]` |
| `OWNS_RESOURCE` | `resolvedAt` | `instant` | no | When the link engine last found the evidence for this ownership | `2026-09-30T12:00:00Z` |
| `OWNS_RESOURCE` | `acceptedBy` | `string` | no | Who accepted the candidate link or stated the ownership by hand | `dan` |
| `OWNS_RESOURCE` | `acceptedAt` | `instant` | no | When the candidate link was accepted or the ownership stated by hand | `2026-09-30T12:00:00Z` |
| `CANDIDATE_LINK` | `candidateId` | `string` | yes | Stable id of the candidate, derived from the resource and repository keys | `3f9a0c1d2b4e5f60` |
| `CANDIDATE_LINK` | `status` | `string`, one of `pending`, `conflict`, `rejected`, `superseded`, `accepted` | yes | Where the candidate stands in review: open, decided, or replaced by another decision | `pending` |
| `CANDIDATE_LINK` | `rule` | `string`, one of `tag`, `deployment`, `iac`, `naming` | yes | The link rule whose evidence is strongest for this pair | `naming` |
| `CANDIDATE_LINK` | `evidence` | `string[]` | no | What the rule found, as key=value entries, for the reviewer to weigh | `["name=billing-prod"]` |
| `CANDIDATE_LINK` | `evidenceHash` | `string` | yes | Hash of the rule and its evidence; a rejection holds until the evidence changes | `0123456789abcdef` |
| `CANDIDATE_LINK` | `createdAt` | `instant` | yes | When the link engine first proposed this candidate | `2026-09-30T12:00:00Z` |
| `CANDIDATE_LINK` | `rejectedBy` | `string` | no | Who rejected the candidate, which then stays rejected | `dan` |
| `CANDIDATE_LINK` | `rejectedAt` | `instant` | no | When the candidate was rejected by a reviewer | `2026-09-30T12:00:00Z` |
| `DEPENDS_ON` | `kind` | `string`, one of `library`, `api`, `event`, `data`, `cmdb` | yes | What sort of dependency this is | `library` |
| `DEPENDS_ON` | `manifest` | `string` | no | File the dependency was read from, with its path from the repository root in a monorepo | `frontend/package.json` |
| `DEPENDS_ON` | `version` | `string` | no | The version the manifest asks for, as written | `^3.5.0` |
| `DEPENDS_ON` | `scope` | `string`, one of `runtime`, `dev` | no | Whether the dependency is needed to run or only to build | `runtime` |
| `DEPENDS_ON` | `relType` | `string` | no | The source system's own name for the relationship, e.g. a CMDB's 'Depends on::Used by' | `Depends on::Used by` |
| `BUILT_FROM` | `commitSha` | `string` | no | The commit the artifact was built from | `9fceb02d0ae598e95dc970b74767f19372d61af8` |
| `PROVIDES` | `path` | `string` | no | The directory the service is built from, relative to the repository root; absent for the whole repository | `services/billing` |
| `CITES` | `query` | `string` | no | The query whose answer named the fact, such as blastRadius | `blastRadius` |
| `CITES` | `confidenceSeen` | `float` | no | The fact's confidence when the decision was recorded | `0.95` |
| `CITES` | `observedAtSeen` | `instant` | no | When the fact's source had last observed it, as the decision saw it | `2026-11-30T09:00:00Z` |
| `CITES` | `validToSeen` | `instant` | no | When the fact had ended, if it had, as the decision saw it | `2026-12-31T00:00:00Z` |
| `OUTCOME_OF` | `outcomeKind` | `string` | yes | What came of the decision, by the outcome's type and state, such as deployment.failed | `deployment.failed` |
| `OUTCOME_OF` | `observedAt` | `instant` | yes | When the outcome's source observed it | `2026-12-01T11:00:00Z` |

## Source systems

What `provenance.sourceSystem` may name. A write through the API naming any source but
`manual` also needs that source's scope; see [Authentication](/guide/auth#source-scopes).

| Source | Scope to write as it | Description |
| --- | --- | --- |
| `manual` | `graph:write` | Stated through the API by the principal that made the write. Needs graph:write only |
| `github` | `graph:write:github` | Repositories, teams, manifests and ownership read from GitHub by the GitHub connector |
| `github-actions` | `graph:write:github-actions` | Pipelines, artifacts and deployments reported by GitHub Actions workflows (POST /api/v1/ingest/deployment) and read from their runs, packages and deployments by the github-actions connector |
| `servicenow` | `graph:write:servicenow` | Configuration items, change requests and incidents read from ServiceNow by the ServiceNow connector |
| `aws` | `graph:write:aws` | Cloud resources read from AWS. Declared for the AWS connector; none ships yet |
| `link-engine` | `graph:write:link-engine` | Ownership and candidate links the link resolution engine infers from the evidence other sources wrote (#28) |
| `dogfood-seed` | `graph:write:dogfood-seed` | What the dogfood seed job reads from this repository (POST /api/v1/ingest/seed) |
| `sdlc-knowledge-graph` | `graph:write:sdlc-knowledge-graph` | The graph's record of itself: the sync runs and connector states it keeps |

## Context pack templates

What `POST /api/v1/context-pack` may name as its `template`. A step walks an edge by its name or
its inverse; `{min..max}` marks one repeated that many times (a min of 0 may skip it), `[current]`
one that keeps only the deployments still running, and `{key: value}` one narrowed to edges holding
that value.

| Template | Starts from | Owners | Walks | Description |
| --- | --- | --- | --- | --- |
| `change-impact` | Repository, Service | yes | `DEPENDED_ON_BY{0..4} > BUILDS > DEPLOYED_TO [current] > TO_ENVIRONMENT` | What a change to a repository or service reaches, where that is running now, and who owns it |
| `incident-triage` | CloudResource | no | `OWNED_BY_REPO > HAS_PIPELINE`<br>`OWNED_BY_REPO > RELATES_TO_CI`<br>`OWNED_BY_REPO > BUILDS > DEPLOYED_TO [current]`<br>`OWNED_BY_REPO > DEPENDS_ON {kind: api} > BUILDS > DEPLOYED_TO [current]` | What stands behind a failing cloud resource - the code that owns it, its pipelines, service records, what is deployed and the APIs it calls |
| `data-consumers` | CloudResource | yes | `DEPENDED_ON_BY {kind: data}` | Who reads a data store, and the teams that own them |
