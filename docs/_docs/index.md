# ScalaISL

ScalaISL is an experimental Scala 3 interface to the Integer Set Library.
It keeps ISL's expressive model while making routine use feel like ordinary
Scala: constructors live in companions, operations are methods, contexts are
contextual parameters, and native failures become clear exceptions.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val all = Set("{ [i] : 0 <= i < 10 }")
val even = Set("{ [i] : exists k : i = 2k }")
val selected = all.intersect(even)

val empty: Boolean = selected.isEmpty
val description: String = selected.toString
```

The following guides describe the small set of conventions used throughout
the generated API. Every code example is compiled as part of the Scaladoc
build, so it stays aligned with the bindings.

- [Scala API conventions](scala-api.html) covers contexts, construction,
  naming, enums, and value-style transformations.
- [Results and errors](results-and-errors.html) explains `Boolean`, `Unit`,
  sizes, `Option`, and `IslError`.
- [Lifetimes and callbacks](lifetimes-and-callbacks.html) describes automatic
  cleanup and callback registrations.
- [Equality and hashing](equality-and-hashing.html) records the intentionally
  conservative current policy.
