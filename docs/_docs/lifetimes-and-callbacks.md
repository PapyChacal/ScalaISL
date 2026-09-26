---
title: Lifetimes and callbacks
---

# Lifetimes and callbacks

ScalaISL keeps native lifetime mechanics out of ordinary application code.
There is no `close` protocol to thread through every expression.

## Values are cleaned up automatically

Owned native values register a JVM cleaner. When a wrapper is no longer
reachable, its native release operation becomes eligible to run. Cleanup is
best-effort rather than prompt, so applications should still avoid retaining
large graphs unnecessarily.

```scala
import com.github.papychacal.isl.*

def makeDomain(using Ctx): Set =
  val parsed = Set("{ [i] : 0 <= i < 100 }")
  parsed.coalesce

given Ctx = Ctx()
val domain: Set = makeDomain
```

Borrowed values, such as objects supplied temporarily to a callback, do not
register their own cleanup action. This distinction is automatic in the public
API.

## Consuming operations remain value-like

When ISL would consume an argument, ScalaISL passes a native copy. Chaining is
convenient, while retaining an earlier value remains safe.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val base = Set("{ [i] : 0 <= i < 10 }")

val named = base.setTupleName("Index")
val restricted = base.intersect(Set("{ [i] : i <= 4 }"))

val baseStillWorks: Boolean = base.isBounded
```

## Callbacks used only during a call need no handle

Traversal callbacks remain reachable for the duration of the native call.
They return `IslStat` or `IslBool` when ISL expects the callback itself to
signal success, failure, or a Boolean decision.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [i] : 0 <= i < 3 }")

var visited = 0
set.foreachPoint(
  (_, _) =>
    visited += 1
    IslStat.Ok,
  null
)
```

## Persistent callbacks return a registration

When ISL stores a callback beyond the installing call, ScalaISL returns a
`CallbackRegistration`. Keep the registration reachable for as long as the
configured value may invoke that callback. The configured ISL value is in
`registration.value`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val build = AstBuild.apply

val registration: CallbackRegistration[AstBuild] =
  build.setBeforeEachMark(
    (_, _, _) => IslStat.Ok,
    null
  )

val configuredBuild: AstBuild = registration.value
```
