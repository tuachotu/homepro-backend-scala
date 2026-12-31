# 030 · Administrator-assisted onboarding

Use the existing AD and HO assignments and existing resource paths. Resolve the actor from a verified Firebase token and active application user on every request. Check the target separately. No custom token claim or client role can grant AD access.

Login is read-only. A verified Firebase identity without an active application mapping receives 403, including after soft deletion. Repeated login cannot grant HO or reactivate a user.

An administrator identifies an existing enabled Firebase account by UID. This keeps credentials out of the application API and gives first login a stable lookup key. An unknown account requires separate identity setup. Never merge by name, phone or email.

Use transaction-scoped PostgreSQL advisory locks for concurrent registration of a UID and concurrent home creation for an owner. Each write pair uses a single data-changing CTE. Preserve the application's one-home policy, even though the ownership table supports multiple associations. Keep the administrator as creator and the homeowner as owner.

The pilot covers user registration, listing, detail and home listing and creation. Inventory, photos and support retain their resource-specific permissions. No assignment model, schema migration or new framework is required.
