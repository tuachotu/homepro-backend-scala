# Scoped administrator inventory access

Extend the [onboarding decision](030-admin-onboarding.md) only for item and photo reads and creation. After server-side role resolution, check the home or join the item to its home before granting AD access. Other callers require existing membership. The actor is the creator and gains no ownership. Leave membership checks used by deletion and primary-photo changes independent of this permission.
