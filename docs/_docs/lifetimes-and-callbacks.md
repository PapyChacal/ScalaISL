---
title: Lifetimes and callbacks
---

# Lifetimes and callbacks

ScalaISL manages value lifetimes automatically. There is no `close` protocol
to thread through every expression.

## Values are cleaned up automatically

Values register a cleaner (`java.lang.ref.Cleaner`, on the JVM and on Scala
Native). When a wrapper is no longer reachable, its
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

Values supplied to a callback are ordinary values: they need no manual cleanup,
and a callback may keep them after it returns. When ISL hands an object over,
its wrapper takes ISL's reference; when ISL keeps the object, the wrapper takes
a reference of its own. The one exception is the printer passed to the print
callbacks of `AstPrintOptions`, which the callback must return.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val pieces = scala.collection.mutable.ListBuffer.empty[BasicSet]
Set("{ [i] : 0 <= i < 3 or 10 <= i < 13 }").foreachBasicSet(piece => pieces += piece)
val firstPiece: BasicSet = pieces.head
```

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
return `Unit`, or `Boolean` when ISL asks for a decision, and throw to report
failure. Callbacks are ordinary Scala closures: ISL's
`void *user` argument is used internally to find them, so it does not appear in
the Scala API.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [i] : 0 <= i < 3 }")

var visited = 0
set.foreachPoint(_ => visited += 1)

val tree = AstBuild().nodeFromScheduleMap(UnionMap("{ S[i, j] -> [i, j] : 0 <= i, j < 4 }"))
var outermost = 0
// `false` skips the children of the node just visited.
tree.foreachDescendantTopDown { _ =>
  outermost += 1
  false
}
```

## Persistent callbacks return a registration

Long-lived callbacks return a `CallbackRegistration`. Keep the registration
reachable for as long as the configured value may invoke that callback. The
configured value is in `registration.value`. If ISL invokes a callback whose
registration has been collected, the invocation reports an error to ISL instead
of running the callback.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val build = AstBuild()

val registration: CallbackRegistration[AstBuild] =
  build.setBeforeEachMark((_, _) => ())

val configuredBuild: AstBuild = registration.value
```
