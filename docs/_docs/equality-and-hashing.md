---
title: Equality and hashing
---

# Equality and hashing

ScalaISL currently keeps semantic operations separate from JVM identity
equality and hashing. A unified value-based policy is future work.

## Semantic equality is `isEqual`

Semantic equality is an ordinary method returning `Boolean`. If the comparison
cannot be completed, it throws `IslError`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val compact = Set("{ [i] : 0 <= i <= 2 }")
val split = Set("{ [i] : 0 <= i <= 1; [i] : i = 2 }")

val sameValue: Boolean = compact.isEqual(split)
```

## JVM equality remains reference equality

Scala `==` and `equals` currently use wrapper identity. Use `isEqual` when
asking whether two values describe the same mathematical object. Lists are
Scala sequences but keep identity too: `Seq`'s elementwise equality would
compare their elements by identity anyway.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val first = Set("{ [i] : 0 <= i < 4 }")
val second = Set("{ [i] : 0 <= i < 4 }")

val semanticEquality: Boolean = first.isEqual(second)
val referenceEquality: Boolean = first == second
```

## Hash operations are explicit

`hash` is an explicit operation and remains separate from JVM `hashCode`.
`hashCode` follows the wrapper's identity equality.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [i] : 0 <= i < 4 }")

val explicitHash: Int = set.hash
val identityHash: Int = set.hashCode()
```

For now, wrapper keys in a `Set` or `Map` use identity. Choose an
application-specific canonical key when semantic keys are needed.
