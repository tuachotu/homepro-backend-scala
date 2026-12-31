# Administrator inventory and photos

Implemented the [inventory contracts](../SPEC.md) with existing Akka HTTP services and PostgreSQL tables. In-process tests cover membership, invalid requests, actor attribution, missing targets, multipart upload and deletion boundaries. No schema change. A live import requires separate approval.
