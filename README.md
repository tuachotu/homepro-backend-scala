# HomePro Backend - Scala

**HomePro Backend** is a high-performance, scalable home services platform backend built with **Scala 3**, **Akka HTTP**, and **PostgreSQL**. It provides a robust foundation for managing users, roles, and support requests with Firebase authentication integration.

---

## 🚀 Features

- **🔥 High Performance**: Built with Akka HTTP for non-blocking, reactive request handling
- **🗄️ Direct SQL Control**: Raw PostgreSQL queries with HikariCP connection pooling (no ORM overhead)
- **🔐 Firebase Authentication**: Secure authentication using Firebase Admin SDK
- **👥 Role-Based Access Control**: Flexible user role management system
- **📝 Support Request Management**: Complete lifecycle management for service requests
- **📊 Structured Logging**: JSON-structured logs with Logstash integration
- **♻️ Soft Delete Support**: Logical deletion with audit trails
- **🛡️ SQL Injection Protection**: Prepared statements with parameter binding
- **⚡ Connection Pooling**: Optimized database connections with HikariCP

---

## 🏗️ Architecture

```
com.tuachotu
├── controller/          # HTTP request handlers
│   ├── UserController
│   └── SupportRequestController
├── service/            # Business logic layer
│   ├── UserService
│   ├── RoleService
│   └── SupportRequestService
├── repository/         # Data access layer (Raw SQL)
│   ├── UserRepository
│   ├── RoleRepository
│   ├── UserRoleRepository
│   └── SupportRequestRepository
├── model/
│   ├── db/            # Database entities
│   ├── request/       # API request models
│   └── response/      # API response models
├── util/              # Utilities
│   ├── ConfigUtil     # Configuration management
│   ├── LoggerUtil     # Structured logging
│   ├── FirebaseAuthHandler
│   └── TimeUtil
└── db/                # Database connection management
    └── DatabaseConnection
```

---

## 🛠️ Tech Stack

- **Language**: Scala 3.5.0
- **Framework**: Akka HTTP 10.2.10
- **Database**: PostgreSQL 12+
- **Connection Pool**: HikariCP 5.1.0
- **Authentication**: Firebase Admin SDK 9.4.2
- **JSON**: Spray JSON 1.3.6
- **Logging**: SLF4J + Logback + Logstash
- **Build Tool**: sbt 1.10.1

---

## 📋 Prerequisites

- **Java**: OpenJDK 11+
- **Scala**: 3.5.0
- **PostgreSQL**: 12+
- **sbt**: 1.10.1+
- **Firebase Project**: For authentication

---

## Local onboarding checks

With JDK 11 and sbt 1.10.1, run the following from the repository root.

```bash
sbt compile test "Test/runMain com.tuachotu.OnboardingTest"
```

The explicit test main runs Akka HTTP in process. Every run starts with an AD operator, two HO users and empty property storage. It supplies synthetic verified identities and repository results, registers another homeowner, checks subsequent login, and tests isolation, validation and conflicts. It requires no database, cloud credentials or running server. The initial build downloads dependencies.

See [SPEC.md](SPEC.md) for contracts and [the task record](tasks/030-admin-onboarding.md) for verification limits.

## 🚀 Quick Start

### 1. Clone the Repository

```bash
git clone https://github.com/tuachotu/homepro-backend-scala.git
cd homepro-backend-scala
```

### 2. Use an isolated PostgreSQL database

Use an existing local HomePro test schema including notes, home ownership and the AD and HO roles. A preassigned administrator and two separate homeowner identities are needed for manual role checks. This repository does not ship a schema installer. Never point the collection at production.

### 3. Configure Environment Variables

**Required:**
```bash
# Local photo storage (uses the existing AWS credential chain)
export HOME_PRO_ENV=local
export HOME_PRO_S3_BUCKET=homepro-photos-dev-us-east-1

# Database Configuration (Required)
export HOME_PRO_DB_USER="your_postgresql_username"
export HOME_PRO_DB_PASSWORD="your_postgresql_password"

# Firebase Configuration (Required for authentication)
export FIREBASE_CONFIG_PATH="/path/to/your/firebase-service-account.json"
```

**Optional (have defaults):**
```bash
# Database URL (defaults to localhost:5432/homepro)
export HOME_PRO_DB_URL="jdbc:postgresql://localhost:5432/homepro"

# Connection Pool Settings
export HOME_PRO_DB_MAX_POOL_SIZE="10"
export HOME_PRO_DB_MIN_IDLE="5"
export HOME_PRO_DB_CONNECTION_TIMEOUT="30000"
export HOME_PRO_DB_IDLE_TIMEOUT="600000"
export HOME_PRO_DB_MAX_LIFETIME="1800000"
```

### Photo storage startup check

Local mode is the default. The service checks the effective bucket before starting Akka and when constructing the S3 service. A missing local bucket, an unexpected bucket or an unknown environment stops startup. Uploads, presigned reads and deletes share the validated bucket in us-east-1. AWS credential resolution is unchanged. This check does not restrict the credentials themselves.

Run `sbt "Test/runMain com.tuachotu.PhotoBucketTest"` to test the configuration without AWS access. Start a new shell or reload your exports and launch a fresh sbt process after changing the settings. Confirm the startup message names the development bucket before testing photos. Existing photo records contain relative keys, so an object must exist in the selected bucket to be readable. No photos are copied automatically.

### 4. Build and Run

```bash
# Compile the project
sbt compile

# Run the application
sbt run
```

The server will start on `http://localhost:2107`

---

## ⚙️ Configuration

### Database Configuration (`application.conf`)

```hocon
database {
  url = "jdbc:postgresql://localhost:5432/homepro"
  url = ${?HOME_PRO_DB_URL}
  user = ${?HOME_PRO_DB_USER}
  password = ${?HOME_PRO_DB_PASSWORD}
  maxPoolSize = 10
  maxPoolSize = ${?HOME_PRO_DB_MAX_POOL_SIZE}
  minIdle = 5
  minIdle = ${?HOME_PRO_DB_MIN_IDLE}
  connectionTimeout = 30000
  idleTimeout = 600000
  maxLifetime = 1800000
}

server {
  port = 2107
}

firebase {
  auth {
    config-path = ${?FIREBASE_CONFIG_PATH}
  }
}
```

---

## 📊 Database Schema

The application uses the following main tables:

- **`users`**: User accounts with Firebase integration
- **`roles`**: System roles (admin, homeowner, expert, manager)
- **`user_roles`**: User-role assignments (many-to-many)
- **`support_requests`**: Service request management

All tables support soft deletion with `deleted_at` timestamps.

---

## 🔌 API Endpoints

### Users and homes

Login requires an active application account. A valid Firebase identity alone receives 403 until an administrator registers it through `POST /api/users`. A deleted account also receives 403. Login never creates users, restores accounts or assigns roles.

See [the onboarding API](SPEC.md) for GET and POST under `/api/users` and `/api/homes`, login and user detail. The companion collection is `HomePro_API.postman_collection.json` in `tuachotu/HomrProPostmanCollection`. Follow its local onboarding instructions for the administrator and homeowner tokens. Manual calls require a test Firebase project, permission to look up users and a writable test database.

### Support Requests
- `GET /support-requests` - List support requests
- `GET /support-requests/{id}` - Get support request by ID
- `POST /support-requests` - Create new support request
- `PUT /support-requests/{id}/status` - Update request status
- `PUT /support-requests/{id}/assign` - Assign expert

### Role management
Role assignments are managed outside the onboarding API.

---

## 🔍 Logging

The application uses structured JSON logging:

```scala
// Example log output
{
  "timestamp": "2025-08-03T13:45:30.123Z",
  "level": "INFO",
  "logger": "com.tuachotu.repository.UserRepository",
  "message": "User created",
  "userId": "550e8400-e29b-41d4-a716-446655440000",
  "rowsAffected": 1
}
```

Logs are configured in `logback.xml` and can be easily integrated with log aggregation systems.

---

## 🏗️ Development

### Building

```bash
# Compile
sbt compile

# Run tests (when available)
sbt test

# Create assembly JAR
sbt assembly
```

### Testing

#### S3 Integration Tests

The project includes comprehensive tests for S3 photo storage and presigned URL generation:

**Prerequisites:**
- Database running with test data (users, homes, photos)
- AWS credentials configured (environment variables or IAM roles)
- Environment variables set: `HOME_PRO_DB_USER`, `HOME_PRO_DB_PASSWORD`, `FIREBASE_CONFIG_PATH`

**Available Tests:**

```bash
# Test S3 Service directly (no database dependency)
# Verifies AWS connectivity and context-based URL generation
sbt "Test/runMain com.tuachotu.testS3Service"

# Test end-to-end S3 integration with real database data  
# Verifies User → Home → Photos → Presigned URLs flow
sbt "Test/runMain com.tuachotu.testS3Integration <user-id>"

# Example with actual user ID:
sbt "Test/runMain com.tuachotu.testS3Integration a8f65408-8bce-4662-8fb3-d072b1f6dd34"
```

**What the tests verify:**
- ✅ Context-based S3 path construction: `{home_id}/{filename}`
- ✅ AWS S3 connectivity and presigned URL generation
- ✅ 1-hour URL expiration configuration
- ✅ Priority logic: homeItemId → homeId → userId → fallback
- ✅ Integration with PhotoService and HomeService

**S3 Photo Storage Architecture:**
- **Database**: Stores only filename in `photos.s3_key` field
- **S3 Structure**: Photos organized as `{context_id}/{filename}`
  - Home photos: `{home_id}/kitchen.jpg`
  - Home item photos: `{home_item_id}/bathroom_sink.jpg`  
  - User photos: `{user_id}/profile_pic.jpg`

### Code Style

The project follows Scala 3 best practices:
- Functional programming principles
- Immutable data structures
- Type safety with case classes
- Resource management with `Using`

---

## 🚢 Deployment

### Docker Deployment

```dockerfile
FROM openjdk:11-jre-slim

COPY target/scala-3.5.0/http-assembly-0.1.0.jar app.jar

EXPOSE 2101

CMD ["java", "-jar", "app.jar"]
```

### Environment Setup

```bash
# Production environment variables
# Required before deploying this build. Leave HOME_PRO_S3_BUCKET unset
# to use the existing production bucket in prod mode.
export HOME_PRO_ENV=prod
export HOME_PRO_DB_URL="jdbc:postgresql://prod-postgres:5432/homepro"
export HOME_PRO_DB_USER="prod_user"
export HOME_PRO_DB_PASSWORD="secure_password"
export FIREBASE_CONFIG_PATH="/etc/firebase/service-account.json"
```

---

## 🤝 Contributing

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/amazing-feature`)
3. Commit your changes (`git commit -m 'Add amazing feature'`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

### Code Guidelines

- Follow Scala 3 conventions
- Add appropriate logging to new features
- Include error handling
- Write clean, self-documenting code
- Update documentation as needed

---

## 📝 License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.

---

## 👥 Support

- **Author**: Vikrant Singh
- **Email**: vikrant.thakur@gmail.com
- **Issues**: Please use GitHub Issues for bug reports and feature requests

---

## 📈 Performance

- **Connection Pooling**: HikariCP with configurable pool sizes
- **Non-blocking I/O**: Akka HTTP for concurrent request handling
- **Efficient SQL**: Direct queries without ORM overhead
- **Resource Management**: Automatic cleanup of database connections

---

## 🔒 Security

- **Firebase Authentication**: Secure user authentication
- **SQL Injection Protection**: Prepared statements only
- **Input Validation**: Request validation at controller layer
- **Audit Trails**: Soft delete with modification tracking

---

*Built with ❤️ using Scala 3 and Akka HTTP*

## Home statistics

GET /api/homes?userId={userId} includes stats.total_observations for every authorized home. This integer counts existing home_items rows of type observation, including emergency observations. It is zero for empty homes. The inclusive total_items stays compatible with existing clients. For 25 items including three observations, display 22 inventory items and three observations.

Compare the count with all pages of GET /api/homes/{homeId}/items?type=observation for the same authorized home. Verify another homeowner cannot access the records. The existing item and photo APIs, access checks and database schema remain in use.
