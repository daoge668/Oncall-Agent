# SuperBizAgent

Spring Boot + Spring AI based OnCall assistant with RAG, AIOps, JWT authentication, and MySQL-backed chat history.

## Stack

- Java 17
- Spring Boot 3.2.0
- Spring Security + JWT
- MySQL 8.0
- Redis 7
- Milvus
- DashScope / Spring AI

## Local Start

1. Start infrastructure:

```bash
docker compose -f vector-database.yml up -d
```

The compose file starts Milvus, Attu, MySQL, and Redis. MySQL defaults:

- host: `localhost`
- port: `3306`
- database: `super_biz_agent`
- username: `root`
- password: `root`

Redis defaults:

- host: `localhost`
- port: `6379`

2. If you use an external MySQL, run:

```bash
mysql -uroot -p < sql/schema.sql
```

3. Start the application:

```bash
mvn spring-boot:run
```

4. Open:

```text
http://localhost:9900
```

## Configuration

The application reads these environment variables:

```bash
MYSQL_HOST=localhost
MYSQL_PORT=3306
MYSQL_DB=super_biz_agent
MYSQL_USER=root
MYSQL_PASSWORD=root
REDIS_HOST=localhost
REDIS_PORT=6379
REDIS_PASSWORD=
JWT_SECRET=change-this-secret-to-at-least-32-bytes-long
JWT_EXPIRE_MINUTES=120
CHAT_CONTEXT_RECENT_PAIRS=20
CHAT_CONTEXT_COMPRESS_AFTER_PAIRS=10
CHAT_CONTEXT_SUMMARY_MAX_TOKEN=1200
CHAT_CONTEXT_SUMMARY_ENABLED=true
DASHSCOPE_API_KEY=your-api-key
```

Use a strong `JWT_SECRET` with at least 32 bytes in real environments.

## Auth APIs

Register:

```bash
curl -X POST http://localhost:9900/api/auth/register \
  -H "Content-Type: application/json" \
  -d '{"username":"demo","password":"demo123456","nickname":"Demo"}'
```

Login:

```bash
curl -X POST http://localhost:9900/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"demo","password":"demo123456"}'
```

Use the returned token:

```bash
curl http://localhost:9900/api/auth/me \
  -H "Authorization: Bearer <token>"
```

Logout writes the token `jti` into Redis blacklist until the JWT expires:

```bash
curl -X POST http://localhost:9900/api/auth/logout \
  -H "Authorization: Bearer <token>"
```

## Chat APIs

All `/api/**` endpoints except `/api/auth/**` require `Authorization: Bearer <token>`.

Normal chat:

```bash
curl -X POST http://localhost:9900/api/chat \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer <token>" \
  -d '{"Id":null,"Question":"What is Milvus?"}'
```

Stream chat:

```bash
curl -N -X POST http://localhost:9900/api/chat_stream \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer <token>" \
  -d '{"Id":"session-id","Question":"Continue"}'
```

History:

- `GET /api/chat/sessions`
- `GET /api/chat/sessions/{sessionId}/messages`
- `GET /api/chat/session/{sessionId}`
- `POST /api/chat/clear`
- `DELETE /api/chat/sessions/{sessionId}`

Chat sessions and messages are stored in MySQL. Prompt context keeps up to 20 uncompressed user/assistant pairs. With the default settings, the first compression happens after the 20th pair is saved: pairs 1-10 are merged into the rolling summary, while pairs 11-20 remain as original messages. Full original messages are never deleted by context compression.

For an existing database created before rolling summaries were added, run:

```bash
mysql -uroot -p super_biz_agent < sql/alter-chat-session-summary.sql
```
