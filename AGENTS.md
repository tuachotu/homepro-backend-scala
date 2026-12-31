# Backend development

Follow the approved project plan. Check Git status and branch before edits and work on a dedicated feature branch. Keep credentials and local configuration outside Git.

For onboarding, read [the API specification](SPEC.md) and [the authorization decision](decisions/030-admin-onboarding.md). Keep Firebase verification in production. Supply test identities only through in-process test fixtures. Resolve active roles server-side and distinguish actor from owner.

Run `sbt compile test "Test/runMain com.tuachotu.OnboardingTest"`. The explicit main executes the assertions. Keep the sibling Postman collection aligned with API changes. Use isolated test resources only. Tests that reach Firebase, PostgreSQL or S3 require the appropriate separate authorization.
