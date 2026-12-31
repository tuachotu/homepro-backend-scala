# 030 · Administrator-assisted homeowner onboarding

**Local implementation ready for review.** See the API specification in SPEC.md. No migration or deployment is included.

## Changes

- Restricted Firebase UID login to active application users, added administrator-only registration for existing Firebase accounts and restricted paginated user listing to AD.
- Added self or administrator user detail. Kept homeowner self-service and authorized an AD actor to list or create properties for an HO owner.
- Made user and role creation atomic, and home and ownership creation atomic. Preserved the one-home limit.
- Checked indirect ownership for item and home photos before retrieval or upload. Reviewed existing inventory access and actor-bound support requests.
- Updated local setup, API contracts and the companion Postman collection.

## Verification

Run `sbt compile test "Test/runMain com.tuachotu.OnboardingTest"`. Compilation and 59 isolated Akka HTTP scenarios passed. The explicit test main exercises read-only login, repeated denial for unknown identities, soft-deleted users, registration write counts, role assignment boundaries, duplicate registration, role filtering, paging, validation, owner selection, creation locations, missing records, photo access and sanitized failures.

The 22 new companion collection requests were replayed against in-process routes. All 44 JavaScript assertions passed with local substitutes for Postman APIs. PostgreSQL accepted nine prepared statements in a read-only transaction. Preparation checks SQL and schema compatibility, not runtime insert behavior.

## End-to-end verification before the login-only amendment

All 29 loopback HTTP requests passed using three authenticated Firebase identities, Firebase Admin read-only lookup, the Scala controllers and local PostgreSQL. The run verified registration and subsequent login against the same UID, role boundaries, pagination, home creation, creator and owner attribution, photo access, duplicate handling and error responses.

The test harness kept the real SQL operations on one local transaction and intercepted repository commits for rollback. The contents of users, user_roles, homes and home_owners matched their pre-test values afterward. PostgreSQL sequences can advance across rollback. No persistent administrator assignment was made.

Independent commit durability, concurrent requests, successful object storage uploads and execution inside the Postman client remain unverified.
