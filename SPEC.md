# Administrator-assisted homeowner onboarding

Send a Firebase ID token in the Authorization header using the Bearer scheme. Use JSON for request and response bodies. IDs in paths, ownership selectors and responses are application UUIDs. Only registration accepts a Firebase UID.

| Method and path | Access and input | Success |
| --- | --- | --- |
| GET /api/users/login | Verified Firebase identity linked to an active user | 200 user with current roles. |
| GET /api/users | AD only. Optional role, page and limit | 200 array of users |
| POST /api/users | AD only. Exactly one field, firebaseUid | 201 user with Location /api/users/{id} |
| GET /api/users/{userId} | Self or AD | 200 user |
| GET /api/homes?userId={userId} | Self or AD targeting an active HO. Required userId | 200 array of homes with ownership role and stats |
| POST /api/homes | Omit userId for self. AD may supply an active HO target | 201 home summary with Location /api/homes/{id} |

A user has string fields `id`, `name` and `roleType`. The last field retains the login format of comma-separated active role names. No credential, contact or Firebase UID is returned. List pages start at 1 and default to 25 users. The maximum limit is 100. Results use descending creation time and ascending UUID. Role filtering matches an exact active role code, such as HO. A filter accepts 1–64 ASCII letters, digits, hyphens or underscores. Unmatched filters return an empty array.

Registration accepts a nonblank UID of at most 128 characters. The server reads the existing enabled account through Firebase Admin and obtains its profile. It never creates a Firebase password. The application creates the user and HO assignment atomically. Login looks up the same UID and reuses the application ID. A matching contact alone cannot link an account. Deleted identities remain reserved. Profiles that exceed the existing name (500), email (150) or phone (15) column limits return 400 without truncation.

```json
{"firebaseUid":"{{homeowner_firebase_uid}}"}
```

Home creation requires a nonblank name. Address is an optional string and metadata is an optional object of string values. A target UUID belongs in the body. The authenticated actor supplies the audit identity. Only the selected owner receives ownership. An existing home prevents a second creation.

```json
{"name":"Garden","userId":"{{homeowner_id}}","metadata":{"type":"house"}}
```

The creation response includes id, name, optional address, isPrimary, createdAt and message. The list keeps id, name, address, role, created_at, updated_at and stats. The home Location identifies the resource. Use the collection GET to retrieve properties.

## Authorization and errors

Only active application assignments grant AD access. User-supplied roles and creator fields are rejected. Inventory and photos follow the permissions below. Support and deletion permissions remain unchanged.

Errors on the user and home collection routes use a JSON error string such as `{"error":"Forbidden"}`. Invalid bodies, IDs, duplicate or unknown query parameters and invalid limits return 400. Missing or invalid bearer tokens return 401. Authenticated callers lacking permission receive 403 before cross-owner lookup. Missing users and unavailable Firebase targets return 404. Duplicate registrations and second homes return 409. Unexpected service failures return 500 without internal exception details.

GET login is read-only. Missing or invalid tokens return 401. A valid Firebase token with no active application user, including a soft-deleted account, returns 403 with `{"error":"User is not registered."}`. Login never creates a user or assigns a role. Only an administrator can register a new homeowner using POST /api/users. Repeating login after registration returns the same application ID.

## Inventory and photos

An active AD or a member of the parent home may use these routes. Missing authentication returns 401, denied access 403, and a missing target for AD returns 404. The actor supplies no role, owner or creator in the body. The server records the authenticated creator.

| Resource | GET (200) | POST (201 with Location) |
| --- | --- | --- |
| `/api/homes/{homeId}/items` | Array with id, name, type, is_emergency, data and counts. Optional type, emergency, limit (1–100, default 50) and offset (default 0). | JSON such as `{"name":"Pump","itemType":"appliance","isEmergency":false,"data":"{}"}`. The optional data string encodes a JSON object. Returns id and homeId. |
| `/api/photos?homeId={homeId}` | Photo array including id, file_name and signed url | Multipart file field `photo`. Returns id, fileName and photoUrl. |
| `/api/photos?homeItemId={itemId}` | Same fields for the item | Same form, also returns homeItemId. |

Supply exactly one photo selector. An invalid selector or malformed item body returns 400. Keep signed URLs private. AD uploads retain the original file name for display and use the photo UUID under the target prefix for storage to prevent same-name replacement.
