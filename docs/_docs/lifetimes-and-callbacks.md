---
title: Lifetimes and callbacks
---

# Lifetimes and callbacks

ScalaISL manages value lifetimes automatically. There is no `close` protocol
to thread through every expression.

## Values are cleaned up automatically

Values register a JVM cleaner. When a wrapper is no longer reachable, its
resources become eligible for release; the next ScalaISL call releases them on
the calling thread. Cleanup is best-effort rather than prompt, so applications
should still avoid retaining large graphs unnecessarily.

Use ScalaISL from one thread at a time. Pending releases from every context
run during whichever call comes next, so two threads using ScalaISL at the
same time, even with separate contexts, race.

```scala
import com.github.papychacal.isl.*

def makeDomain(using Ctx): Set =
  val parsed = Set("{ [i] : 0 <= i < 100 }")
  parsed.coalesce

given Ctx = Ctx()
val domain: Set = makeDomain
```

Values supplied to a callback are valid for the duration of that callback and
need no manual cleanup.

Contexts are the exception: a `Ctx` is never released. Create one context and
share it, rather than creating a context per operation.

## Transformations remain value-like

Transformations preserve their inputs. Chaining is convenient, while retaining
an earlier value remains safe.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val base = Set("{ [i] : 0 <= i < 10 }")

val named = base.setTupleName("Index")
val restricted = base.intersect(Set("{ [i] : i <= 4 }"))

val baseStillWorks: Boolean = base.isBounded
```

## Callbacks used only during a call need no handle

Traversal callbacks remain reachable for the duration of the operation. They
return `IslStat` or `IslBool` when the callback itself needs to signal success,
failure, or a Boolean decision.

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

Long-lived callbacks return a `CallbackRegistration`. Keep the registration
reachable for as long as the configured value may invoke that callback. The
configured value is in `registration.value`.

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
