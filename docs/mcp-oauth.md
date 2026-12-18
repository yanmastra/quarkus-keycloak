# quarkus-mcp-oauth

Lets AI apps (Claude, ChatGPT, Cursor, ...) use an application over MCP, as one user inside one tenant.

Status: **0.1.0.** AI apps register, the user allows them on a consent page, and they get tokens for the MCP
endpoint. Published to GitHub Packages by the publish workflow (tests run first); to try changes, install it locally.

```sh
cd extensions/quarkus-mcp-oauth
mvn install        # runs the tests, needs Docker for PostgreSQL
```

To test it, from any folder (needs Docker):

```sh
extensions/quarkus-mcp-oauth/integration-tests/run-tests.sh         # automatic tests, then calls to the running test app
extensions/quarkus-mcp-oauth/integration-tests/run-tests.sh serve   # keeps the test app running, to connect a real AI app
```

## Using it

Needs Quarkus 3.33, Hibernate ORM with PostgreSQL, and `quarkus-authentication` 4.2.4, which comes with it. So does
`quarkus-mcp-server-http`.

```xml
<dependency>
    <groupId>io.yanmastra</groupId>
    <artifactId>quarkus-mcp-oauth</artifactId>
    <version>0.1.0</version>
</dependency>
```

```properties
mcp.oauth.base-url=https://example.com
mcp.oauth.scopes.read=shop:read
mcp.oauth.scopes.write=shop:write
mcp.oauth.application-name=Example          # shown on the consent page
mcp.oauth.token-prefix=ex                   # tokens start with exa_, exr_; lets secret scanners spot a leak
# mcp.oauth.write-enabled=true              # only once the application has tools that change things
# mcp.oauth.signing-key=...                 # 32+ characters; needed when several instances run
# mcp.oauth.enabled=false                   # MCP and OAuth endpoints answer 404
```

Other settings, with their defaults: `access-token-lifetime` (1 hour), `refresh-token-lifetime` (30 days, a new one on
each use), `connection-lifetime` (90 days, then connect again), `code-lifetime` (60 seconds), and
`rate-limits.register-per-hour` (20 per address), `rate-limits.token-per-minute` (60 per address),
`rate-limits.mcp-per-minute` (600 per connection).

The application implements one bean:

```java
@ApplicationScoped
public class MyAccessProvider implements McpAccessProvider {

    /** Who is logged in on the web, for the consent page. */
    public Optional<String> webUserId(SecurityIdentity identity) { ... }

    /** The application's login page, coming back to returnPath (always a local path). */
    public String loginPath(String returnPath) { return "/login?redirect=" + URLEncoder.encode(returnPath, UTF_8); }

    /** Tenants this user may connect; empty when none. accessEnabled false shows "turned off". */
    public List<McpTenant> connectableTenants(String userId) { ... }

    /** Optional: where the user switches access on. */
    public String accessSettingsPath(String tenantId) { return "/settings/ai-apps"; }

    /** Asked on EVERY MCP request and refresh, so losing a role works on the next call. */
    public McpAccess resolve(McpConnection connection) {
        // return McpAccess.denied("Agent access is turned off");
        return McpAccess.allowed(username, email, fullName, Set.of("tenant"));
    }
}
```

For its "connected apps" page the application injects `McpConnections`: `list(tenantId)` and `revoke(tenantId, id, by)`.
The consent page is plain; give it the application's design with a bean implementing `McpConsentPage`. Escape every text
in its models: app names come from strangers.

Tools then see a normal `UserPrincipal`, with `getCurrentTenant()` from the connection.
`McpConnection.of(securityIdentity)` gives the app's name and whether this call may make changes. **Tools that change
something must check `write()` themselves.**

## Tables

`mcp_oauth_client`, `mcp_oauth_connection`, `mcp_oauth_code` and `mcp_oauth_token`, always in the default persistence
unit. Applications where Hibernate creates tables need to do nothing. Others copy `db/mcp-oauth.sql` from the jar into
their next migration. `SchemaScriptTest` keeps the script and the entities the same.

## Endpoints

| Path | What |
|---|---|
| `GET /.well-known/oauth-protected-resource` (and `.../mcp`) | Where to log in for `/mcp` (RFC 9728) |
| `GET /.well-known/oauth-authorization-server` | The endpoints below (RFC 8414) |
| `POST /oauth/register` | An app registers itself (RFC 7591). 1 to 5 `https` return addresses, or `http` on localhost |
| `GET /oauth/authorize` | Login if needed, then the consent page. PKCE `S256` required |
| `POST /oauth/authorize/decision` | Allow or deny; the form is signed for the user and request, 10 minutes |
| `POST /oauth/token` | Code or refresh token for new tokens |
| `POST /oauth/revoke` | Ends a token; a refresh token ends the whole connection (RFC 7009) |

- An app may also use the https address of its **Client ID Metadata Document** as `client_id`. It is fetched only from
  public addresses (checked on the address actually connected to), without redirects, within 3 seconds and 64 KB, and
  kept for a day. Such an app is always a public client (PKCE, no client authentication): its document must allow
  `none`, either in `token_endpoint_auth_methods_supported` (ChatGPT lists `["none", "private_key_jwt"]` and still
  prefers `private_key_jwt` in the older single field) or as `token_endpoint_auth_method`.
- An unknown app or return address gets an error page, **never a redirect**. A loopback return address may use any
  port, which command-line apps need.
- The consent page shows the app's name, the host that receives the access and the tenant. It can't be framed.
  Consent opened on another domain moves to `base-url` first, because login cookies are per domain.
- A code or refresh token works once, also when sent twice at the same moment. Used again, it ends the connection.
- Access switched off: refresh answers `invalid_grant` but the connection stays, so switching on again restores it.
- `resource` is optional because there is one; another value is refused.
- Expired codes, tokens and apps that never connected are deleted every 6 hours.

## How the MCP endpoint is protected

- Only a bearer token in the `Authorization` header counts. Cookies and web tokens are refused, and an agent's token is
  refused on every other page.
- It runs before the web login and always decides about MCP requests. The application's `SecurityLifeCycleService` does
  **not** need to skip `/mcp`.
- All MCP servers of the application are covered, including extra ones with their own path.
- Tokens are random text. The database has only their SHA-256 hash.

| Answer | When |
|---|---|
| `401` with `WWW-Authenticate` | No token, or an unknown, expired or revoked one |
| `403` | The application denied access; the reason is in `error_description` |
| `404` | `mcp.oauth.enabled=false` |
| `429` | More than `rate-limits.mcp-per-minute` calls in a minute on this connection |
| `503` | Checking failed on our side, so the AI app keeps its token and tries again |
