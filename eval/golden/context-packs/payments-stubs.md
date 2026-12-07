# Context pack (1 anchor, depth 2, asOf current, 2/2 nodes)
## [n1] Repository github.com/acme/payments  (anchor)
- host: github.com · org: acme · name: payments · defaultBranch: main
- prov: github conf=1.00 seen=2026-09-01
- [e1] OWNED_BY{pathPatterns=[*]} → [n3] Team payments-team  (conf=1.00, src=github)
- [e2] DEPENDS_ON{kind=library, manifest=build.gradle.kts, version=^3.5.0} → Repository github.com/acme/shared-lib [not included, score 0.76]
- [e3] DEPENDED_ON_BY{kind=api} → Repository github.com/acme/web [not included, score 0.71]
- [e4] DEPENDS_ON{kind=data} → Repository github.com/acme/ledger [not included, score 0.59]
## [n2] Service payments-api
- name: payments-api · tier: gold
- prov: github conf=1.00 seen=2026-09-01
- [e5] DEPENDS_ON{kind=library, manifest=services/api/build.gradle.kts} → [n1] Repository github.com/acme/payments  (conf=1.00, src=github)
- [e6] OWNED_BY → [n3] Team payments-team  (conf=1.00, src=github)
- [e7] DEPENDED_ON_BY{kind=api} → Service checkout [not included, score 0.70]
## [n3] Team payments-team
- name: payments-team · email: payments-team@acme.example
- prov: github conf=1.00 seen=2026-09-01
## Not included
- 1 node below confidence 0.5 · 4 over budget (best: Repository github.com/acme/shared-lib 0.76)
