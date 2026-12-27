# Changelog

All notable changes to the `io.yanmastra` extensions are documented here.
Versions follow [Semantic Versioning](https://semver.org/).

---

## [4.4.0] — 2026-12-27

`quarkus-base` and `quarkus-authentication` 4.4.0; `quarkus-authorization`, `quarkus-microservices-common` and
`quarkus-error-mail-notification` 4.3.2; `quarkus-media-file-manager` 1.0.6; `quarkus-redis-cache` 1.0.2;
`quarkus-mcp-oauth` 0.1.1.

### quarkus-authentication — new login flow (breaking)
The cookie session is replaced by the standard access + refresh token with rotation. No server-side session is kept.

- Access token 5 minutes, refresh token 3 hours from its issue and never past 7 days after login:
  `security.jwt.access-token.lifetime`, `security.jwt.refresh-token.lifetime`,
  `security.jwt.refresh-token.max-lifetime`. `mp.jwt.verify.clock.skew` is no longer the token lifetime
- Both tokens are HttpOnly cookies (`auth-identifier`, `auth-refresh`) that expire with their token. A browser with an
  expired access cookie is refreshed silently; an API client gets 401 and calls refresh
- Access tokens carry `sid` and `auth_time`; `UserPrincipal.getSessionState()` returns `sid`
- Logout and blocking keep a list per user in the key/value cache (`suspended-tokens`): `logout(userId, sessionId)`,
  `logoutAll(userId)`, and their `*Async` variants. It is checked for every mechanism that accepts a token.
  **When the list cannot be read, every request and refresh is refused**
- `SecurityLifeCycleService.onResolveAuthorities(principal, authorities)`: new hook, may run on the event loop.
  `onCreateAccessTokenPayload(userId)` is called at every refresh; return `null` to refuse, and give the payload the
  same id as at login

Upgrading an application:
- `removeSession(sessionId)` / `logout(sessionId)` → `logout(userId, sessionId)`; `checkSession`, `getUserId` and
  `getSessionFromRefreshToken` are removed
- `createAccessToken(payload, expiredAt, issuer, sessionId, refreshToken)` →
  `createAccessToken(payload, issuer, sessionId)`; a token lifetime cannot be chosen per call
- `CookieSessionUtils.createSessionCookie(tokens)` (one cookie) → `createSessionCookie(tokens, responseBuilder)` or
  `createSessionCookies(tokens)`; on logout, `removeSessionCookies(responseBuilder)`
- `cookie.token.enabled` and the response key `cookie_token` are gone
- Everyone has to log in once after the upgrade

Check before upgrading:
- **The access token must fit in a cookie (4 KB).** A browser drops a bigger one, the login then only works by
  refreshing on every request, and a proxy with default buffers (nginx) answers 502 to the login. Keep long
  permission lists out of the token and add them in `onResolveAuthorities`
- An application that does not implement `onCreateAccessTokenPayload` has every refresh refused, so its browser
  users are logged out after 5 minutes
- Services that only verify tokens see a logout only if they share the cache (Redis); otherwise a logged-out token
  works there until it expires (5 minutes)

- Native image: the extension registers the run-time initialization the file cache needs
  (`FileKeyValueCacheStore$RandomHolder`); an application's own `--initialize-at-run-time` for
  `KeyValueCacheUtils$RandomHolder` can be removed

### quarkus-base
- The hot cache also remembers a key that was not found, for the check interval

## [4.3.1] / quarkus-media-file-manager 1.0.5 — unreleased

### quarkus-base
- Hot cache: an in-memory copy in front of the files or Redis, for the caches an application registers with
  `KeyValueCacheUtils.registerHotCache(name)` (`unregisterHotCache` drops the copies; stored values are not touched)
  - A value is served from memory while it is younger than the check interval, then read from the store again, so a
    change or removal made by another instance is seen after at most one check interval
  - An entry not used for the idle TTL is removed from memory by a sweep that runs during normal cache calls (no
    background thread); the value stays in the store and is loaded again on the next read
  - Each hot cache has a memory limit; when it is exceeded, the least recently used entries are removed down to about 90%
  - Settings are global: `kvcache.hot.idle-ttl` (default `10m`), `kvcache.hot.check-interval` (default `1m`),
    `kvcache.hot.max-size` per hot cache (default `20MB`), or `KeyValueCacheUtils.configureHotCache(HotCacheSettings)`
  - Switching the store (`registerStore`/`unregisterStore`) drops all copies
- Expiring values: `saveCache(name, key, value, Duration ttl)` and `saveCacheAsync(..., ttl)` keep the expiry time as a
  second key next to the value. It is checked only in caches registered with `registerTtlCache(name)`, so other caches
  pay no extra read; an expired value is removed with its expiry key, `findCache` returns `null` and a warning is logged.
  The existing `saveCache(name, key, value)` is unchanged; in a TTL cache it also removes an earlier expiry
- Restored the JUnit test dependency and surefire 3.5.3, lost in the merge of the Redis branch

### quarkus-media-file-manager 1.0.5
- Built against `quarkus-base` 4.3.1; all modules now share the parent version (the runtime module pointed at 1.0.3)

## [4.3.0] / quarkus-media-file-manager 1.0.2 — 2026-09-27

### quarkus-redis-cache (new)
- Stores the key/value cache (login sessions, cookie tokens) in Redis instead of local files, using the Quarkus Redis client
  - Add the extension to a service and configure `quarkus.redis.hosts`; no code changes are needed
  - One Redis hash per cache (`<prefix>:<cacheName>`), so a read/write touches one field instead of rewriting a file
  - Values are AES-GCM encrypted; the key is generated by the first instance and kept in Redis, so all instances share it
  - `cache.redis.enabled` (default `true`), `cache.redis.key-prefix` (default `kvcache`), `cache.redis.encrypt` (default `true`)
- Existing local cache files are moved into Redis automatically at start-up (files are kept as `*.migrated` backups)
- Moving back: set `cache.redis.enabled=false` and start once with the extension still present; Redis is drained into local files, then remove the extension
- Services that do not use it get no Redis dependency
- Integration tests default to Quarkus Dev Services (no setup needed); a `manual` test profile connects them to a real
  Redis instead (e.g. `infra/docker`'s `redis` service): `mvn test -Dquarkus.test.profile=manual -DREDIS_PASSWORD=...`
- Docs expanded (`docs/redis-cache.md`) with a "which thread is this on" checklist for anything that calls the cache
  outside a normal blocking endpoint — service classes, Qute rendering, `ErrorEvent` observers, `HtmlErrorMapper`,
  Vert.x handlers. These extensions are consumed by projects we don't control, so we can't audit or limit how a
  consumer wires the cache; calling a blocking method from the Vert.x event loop fails loudly with a message pointing
  at the `*Async` alternative — it doesn't corrupt data or hang, but nothing in this extension can prevent a consumer
  from hitting it
- See `docs/redis-cache.md`

### quarkus-base
- `KeyValueCacheUtils` can now use another storage: new `KeyValueCacheStore` interface and `KeyValueCacheUtils.registerStore(...)`; the public `saveCache`/`findCache`/`removeCache` methods are unchanged
- Added non-blocking `saveCacheAsync`/`findCacheAsync`/`removeCacheAsync` (`Uni`); results are delivered back on the caller's Vert.x context
- Generic, idempotent migration between stores (`KeyValueCacheMigrator`): never overwrites newer data, resumes after a failure, guarded by a lock so several instances can start together
- The local-file logic moved into `FileKeyValueCacheStore` with the same file format; existing cache files keep working
- Fixed the default cache directory: without `cache_directory`/`CACHE_DIRECTORY` it was resolved with `System.getenv("user.dir")` (always `null`), so files went to `./null/.cache_v2`. It is now `./.cache_v2`. **Upgrade note:** services that never set `cache_directory` will not see their old sessions (users log in again); set `cache_directory=./null` to keep using the old location
- Saving a blank value removes the key (as before), but a key that was removed now reads as `null` instead of `""`
- Added unit tests (JUnit 5); surefire updated to 3.5.3

### quarkus-authentication
- Cookie session lookups in `AuthenticationMechanism` no longer block the event loop (required for Redis, and an improvement for local files)
- If the cache cannot be reached, the cookie is treated as absent: the request falls back to the `Authorization` header and is rejected with 401 only if that is missing too
- Added non-blocking `CookieSessionUtils.getSessionValueAsync`/`putSessionToCacheAsync`
- Added `AuthenticationService.createAccessTokenAsync` (payload and refresh-token variants), `checkSessionAsync`, `getUserIdAsync`, `removeSessionAsync`, `logoutAsync`. Use these from reactive endpoints (`Uni`/`@NonBlocking`); the blocking methods keep working on worker threads
- `createAccessToken` now signs the tokens before it writes the session to the cache

### quarkus-authorization, quarkus-microservices-common, quarkus-error-mail-notification
- No functional changes — version aligned with quarkus-base

### quarkus-media-file-manager
- No functional changes — dependency on quarkus-base bumped to 4.3.0

### infra
- Added a `redis` service to `infra/docker/docker-compose.yml` (password via `REDIS_PASSWORD`, port via `REDIS_EXTERNAL_PORT`)

---

## [4.2.1] / quarkus-media-file-manager 1.0.1 — 2026-06-19

### quarkus-base
- Added `UserPermission` class (`io.yanmastra.quarkusBase.security.UserPermission`) extending `java.security.Permission`
  - Name-based `implies()`, `equals()`, `hashCode()`, and `getActions()`
  - Shared across authentication and authorization extensions

### quarkus-authentication
- Implemented `getPermissions()` on `UserSecurityIdentity` — maps user authorities to `UserPermission` objects
- Implemented `getPermissions()` on `UnauthorizedSecurityIdentity` — returns empty set

### quarkus-authorization
- Implemented `getPermissions()` on `UserSecurityIdentity` — maps Keycloak roles to `UserPermission` objects

### quarkus-microservices-common
- Fixed PostgreSQL JDBC URL in integration-tests (removed MySQL-specific `serverTimezone`/`timezone` params)
- Fixed `MediaType` import in integration test (`jakarta.ws.rs.core.MediaType`)

### quarkus-media-file-manager
- No functional changes — version aligned with quarkus-base dependency bump

---

## [4.2.0] — 2026-06-19

- Added `quarkus-media-file-manager` extension (v1.0.0)
  - Image upload with automatic width variants (320, 640px)
  - File upload for non-image types
  - Secured (authenticated) endpoints for both image and file storage
  - Local filesystem and S3/MinIO storage backends
  - Load by file ID + optional size variant
  - Delete by file ID using meta manifest
  - `specificLocation` support for custom path prefixes
- Upgraded all extensions to Quarkus 3.33.2 LTS

---

## [quarkus-mcp-oauth 0.1.0] — 2026-12-18

### Added

- New extension `quarkus-mcp-oauth`: lets AI apps use an application over MCP, as one user inside one tenant: the
  tables, the token check on the MCP endpoint, app registration (and Client ID Metadata Documents), a consent page,
  token, refresh and revocation endpoints, rate limits and a cleanup job. See `docs/mcp-oauth.md`.
- Client ID Metadata Documents that list `none` among their `token_endpoint_auth_methods_supported` are accepted as
  public clients, even when the older single `token_endpoint_auth_method` prefers another method. ChatGPT publishes
  `["none", "private_key_jwt"]` and prefers `private_key_jwt`; it then signs in with PKCE only.

---

## [4.1.4] — 2026-05-19

### Fixed

#### `quarkus-base`
- **`KeyValueCacheUtils` — concurrent request safety** (`KeyValueCacheUtils.java`)
  - Added 32-stripe `ReentrantReadWriteLock` array to prevent `java.nio.channels.OverlappingFileLockException`
    when multiple threads in the same JVM access the same session cache file concurrently.
  - Root cause: `java.nio.channels.FileChannel.lock()` is designed for inter-process locking only.
    Within the same JVM, two threads calling `lock()` on the same file (even with shared read mode)
    throws `OverlappingFileLockException` immediately — it does not queue or wait.
  - **`findCache`** now acquires a JVM-level read lock (`ReadWriteLock.readLock()`) before calling
    the shared `FileChannel.lock()`, allowing multiple concurrent reads without conflict.
  - **`saveCache`** / **`removeCache`** now acquire a JVM-level write lock (`ReadWriteLock.writeLock()`),
    blocking all readers and other writers within the JVM before the exclusive `FileChannel.lock()`.
  - Striped design: 32 fixed lock objects (~1.6 KB total memory) ensure different sessions
    rarely contend; same session always maps to the same stripe and serializes safely.
  - `FileChannel.lock()` calls are preserved for cross-process (multi-instance) safety.

### Changed

- All extensions bumped from **4.1.3 → 4.1.4** to consume the `quarkus-base` fix:
  - `quarkus-authentication`
  - `quarkus-authorization`
  - `quarkus-microservices-common`
  - `media-file-manager`
- `quarkus-error-mail-notification` bumped from **4.1.2 → 4.1.4**.

### Migration

Update the version property in your consumer project's `pom.xml`:

```xml
<properties>
    <quarkus-keycloak.version>4.1.4</quarkus-keycloak.version>
</properties>
```

No API changes — this is a drop-in replacement.

---

## [4.1.3] — previous release

- Error message improvements in authentication flows.
- Version alignment across all extensions.

## [4.1.2] — previous release

- Initial release of `quarkus-error-mail-notification`.
- Various bug fixes across authentication and microservices-common.

## [4.1.1] — previous release

- Stability improvements and dependency updates.

## [4.1.0] — previous release

- Initial 4.1.x release series.

