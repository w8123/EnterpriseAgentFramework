# Java SDK API Reference

This is the public, source-independent API reference for the Java artifacts
declared by the onboarding manifest.

## Capability declaration SDK

Add `reachai-capability-sdk` to each module that declares capabilities.

```java
@ReachCapability(
    name = "order.query",
    title = "Query order",
    description = "Read one authorized order",
    domain = "order",
    sideEffect = ReachSideEffectLevel.READ,
    businessIdentityRequired = true,
    requiredRoles = {"ORDER_READ"},
    timeoutMs = 3000,
    retryLimit = 0)
public OrderView query(
    @ReachParam(name = "orderId", required = true) String orderId) {
    return orderService.query(orderId);
}
```

`@ReachCapability` targets methods and exposes:

```java
String name() default "";
String title() default "";
String description() default "";
String implementationRevision() default "";
String domain() default "";
String module() default "";
String[] tags() default {};
ReachSideEffectLevel sideEffect() default ReachSideEffectLevel.WRITE;
String[] requiredRoles() default {};
boolean businessIdentityRequired() default false;
int timeoutMs() default 0;
int retryLimit() default -1;
```

`@ReachParam` targets parameters or request fields and exposes:

```java
String name() default "";
String description() default "";
boolean required() default false;
String example() default "";
String sourceHint() default "";
String dictType() default "";
boolean sensitive() default false;
```

Return a dedicated response DTO with only explicitly approved fields. Remove secrets and unauthorized business data in the host before returning the result.

Always set an explicit `@ReachParam(name = "...")` for simple parameters in
JDK 8 builds. Keep business authorization inside the business method; metadata
does not replace it.

## Business index search

Expose a read-only business method such as `orders.search` with
`businessIdentityRequired = true`. Grant the Agent access to that method.
The backend selects the index and uses the verified employee identity to
load the latest visible records.

```java
ReachAiInvocationContext employee = ReachAiInvocationContextHolder.getRequired();
ReachBusinessIndex orders = client.businessIndex("orders");
List<OrderView> visible = orders.searchVisible(query, 5,
    ids -> repository.loadVisibleById(employee, ids));
```

Implement `loadVisibleById` in the host application. Apply its tenant,
row and field permissions and return a `Map<String, OrderView>` keyed by
business ID. Omit deleted or inaccessible rows. The SDK preserves the
candidate order. Source versions are hints. If the lookup fails, report
the failure without returning cached index text or unverified candidates.

## Spring Boot Starter Embed API

The runnable application module can inject:

```java
ReachAiEmbedTokenResult ReachAiEmbedTokenClient.exchange(
    ReachAiEmbedTokenRequest request);
```

The request constructor is:

```java
new ReachAiEmbedTokenRequest(
    String agentId,
    String pageKey,
    String pageInstanceId,
    String route,
    String origin,
    ReachAiEmbedPrincipal principal);
```

The principal constructor is:

```java
new ReachAiEmbedPrincipal(
    String externalUserId,
    String globalUserId,
    String userName,
    List<String> roles,
    Map<String, Object> attributes);
```

Resolve the principal from the authenticated server request. Never deserialize
it from browser input. Return only `ReachAiEmbedTokenResult.getToken()`,
`getExpiresIn()` and, when useful, `getSessionHint()` to the browser.

For the Starter's `POST /reachai/embed/token`, implement
`ReachAiEmbedPrincipalResolver.resolve(String agentId)`. Use the seven-argument
principal constructor to append `String businessSessionId` (opaque per login,
never the raw login token) and `Long businessSessionExpiresAt` (epoch seconds).
Revoke that identifier with `ReachAiEmbedTokenClient.revokeBusinessSession`
at logout. For user-scoped operations set `businessIdentityRequired = true`
and enforce authorization in the business service using the signed invocation.

## Installation and configuration

For a new project use `templates/application-reachai.yml` with the platform
root URL, approved one-time `REACHAI_REGISTRY_ENROLLMENT_TOKEN` and a protected,
durable `REACHAI_REGISTRY_CREDENTIAL_STORE_PATH` outside the application.
Leave AppKey and AppSecret unset. After registration keep the store and
remove the enrollment token. Do not request another token on every restart.

Use the manifest `sdkArtifacts` entries and their SHA-256 values. For module
placement, configuration, scan boundaries, callback routing and verification,
continue with `references/java-sdk-access.md`.
