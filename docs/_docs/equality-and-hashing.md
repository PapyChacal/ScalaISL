---
title: Equality and hashing
---

# Equality and hashing

Equality and hashing deliberately remain explicit while ScalaISL is
experimental. This avoids promising JVM collection semantics that ISL's native
representation hashes do not provide.

## Semantic equality is `isEqual`

ISL semantic equality is exposed as an ordinary method returning `Boolean`.
If ISL cannot complete the comparison, the method throws `IslError`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val compact = Set("{ [i] : 0 <= i <= 2 }")
val split = Set("{ [i] : 0 <= i <= 1; [i] : i = 2 }")

val sameValue: Boolean = compact.isEqual(split)
```

## JVM equality remains reference equality

Scala `==` and `equals` currently retain the wrapper's JVM reference semantics.
Use `isEqual` when asking whether two ISL values describe the same object
mathematically.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val first = Set("{ [i] : 0 <= i < 4 }")
val second = Set("{ [i] : 0 <= i < 4 }")

val semanticEquality: Boolean = first.isEqual(second)
val referenceEquality: Boolean = first == second
```

## Native hashes are explicit

Where ISL provides `get_hash`, ScalaISL exposes it as `hash`, not as JVM
`hashCode`. Semantically equal values may have different native
representations—and therefore different native hashes.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [i] : 0 <= i < 4 }")

val nativeRepresentationHash: Int = set.hash
val identityHash: Int = set.hashCode()
```

For now, do not use wrappers directly as semantic keys in a `Set` or `Map`.
Choose an application-specific canonical key when that is needed.
