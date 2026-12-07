# Context pack (1 anchor, depth 1, asOf current, 3/3 nodes)
## [n1] Repository github.com/acme/payments  (anchor)
- [e1] OWNED_BY{pathPatterns=[*]} → [n3] Team payments-team
- [e2] DEPENDS_ON{kind=library, manifest=build.gradle.kts, version=^3.5.0} → [n4] Repository github.com/acme/shared-lib
## [n2] Service payments-api
- [e3] DEPENDS_ON{kind=library, manifest=services/api/build.gradle.kts} → [n1] Repository github.com/acme/payments
- [e4] OWNED_BY → [n3] Team payments-team
## [n3] Team payments-team
## [n4] Repository github.com/acme/shared-lib
## Not included
- 2 over budget (best: Repository github.com/acme/web 0.71)
