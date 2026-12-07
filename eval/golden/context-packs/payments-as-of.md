# Context pack (1 anchor, depth 2, asOf 2026-09-02T00:00:00Z, 2 042/4 096 bytes)
## [n1] Repository github.com/acme/payments  (anchor)
- host: github.com · org: acme · name: payments · defaultBranch: main
- prov: github conf=1.00 seen=2026-09-01
- [e1] OWNED_BY{pathPatterns=[*]} → [n3] Team payments-team  (conf=1.00, src=github)
- [e2] DEPENDS_ON{kind=api} → [n4] Repository github.com/acme/legacy-billing  (conf=1.00, src=github)
- [e3] DEPENDS_ON{kind=library, manifest=build.gradle.kts, version=^3.5.0} → [n5] Repository github.com/acme/shared-lib  (conf=0.95, inferred, src=github)
## [n2] Service payments-api
- name: payments-api · tier: gold
- prov: github conf=1.00 seen=2026-09-01
- [e4] DEPENDS_ON{kind=library, manifest=services/api/build.gradle.kts} → [n1] Repository github.com/acme/payments  (conf=1.00, src=github)
- [e5] OWNED_BY → [n3] Team payments-team  (conf=1.00, src=github)
## [n3] Team payments-team
- name: payments-team · email: payments-team@acme.example
- prov: github conf=1.00 seen=2026-09-01
## [n4] Repository github.com/acme/legacy-billing
- host: github.com · org: acme · name: legacy-billing · defaultBranch: main
- prov: github conf=1.00 seen=2026-09-01
## [n5] Repository github.com/acme/shared-lib
- host: github.com · org: acme · name: shared-lib · defaultBranch: main
- prov: github conf=1.00 seen=2026-09-01
- [e6] OWNED_BY → [n7] Team platform  (conf=1.00, src=github)
## [n6] Repository github.com/acme/web
- host: github.com · org: acme · name: web · defaultBranch: main
- prov: github conf=1.00 seen=2026-09-01
- [e7] DEPENDS_ON{kind=api} → [n1] Repository github.com/acme/payments  (conf=0.80, inferred, src=github)
## [n7] Team platform
- name: platform · email: platform@acme.example
- prov: github conf=1.00 seen=2026-09-01
## [n8] Service checkout
- name: checkout · tier: silver
- prov: github conf=1.00 seen=2026-09-01
- [e8] DEPENDS_ON{kind=api} → [n2] Service payments-api  (conf=0.90, inferred, src=github)
## Not included
- 1 node below confidence 0.5
