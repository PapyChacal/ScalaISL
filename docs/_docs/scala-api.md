---
title: Scala API conventions
---

# Scala API conventions

The public API follows a few predictable rules so that unfamiliar types and
operations are still easy to discover and read.

## Contexts are contextual parameters

Operations that create values need a `Ctx`. Declare it once as a contextual
value; constructors then receive it through a Scala 3 `using` parameter.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val domain = Set("{ [row, column] : 0 <= row < 4 and 0 <= column < 8 }")
val relation = Map("{ [i] -> [j] : j = i + 1 }")
val answer = Val(42)
```

A function can state the same requirement without choosing where the context
comes from.

```scala
import com.github.papychacal.isl.*

def nonNegative(using Ctx): Set =
  Set("{ [i] : i >= 0 }")
```

## Constructors and methods

Construction lives in companion objects, with the most direct constructor
usually named `apply`. Operations on a value are methods on that value.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val left = Set("{ [i] : 0 <= i < 8 }")
val right = Set("{ [i] : 4 <= i < 12 }")

val overlap: Set = left.intersect(right)
val combined: Set = left.union(right)
val simplified: Set = combined.coalesce
```

Related construction forms are overloads, so the Scala type system selects the
right one from the argument types.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val parsed: Id = Id("identifier")
val allocated: Id = Id("identifier", null)
```

## Scala-shaped names

Query names omit an unnecessary `get` prefix. Parameterless queries omit empty
parentheses, and text conversion uses `toString`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [x, y] : x >= 0 and y >= 0 }")

val dimensions: Int = set.dim(DimType.IslDimSet)
val bounded: Boolean = set.isBounded
val rendered: String = set.toString
```

In the uncommon case where the shorter name is already occupied, the method
keeps its `get` prefix.

```scala
import com.github.papychacal.isl.*

def copiedChild(node: ScheduleNode): ScheduleNode =
  node.getChild(0)
```

## Transformations preserve their inputs

Transformations return an updated value while leaving their inputs usable.
Methods named `set...` therefore return a value rather than mutating through
Scala assignment syntax.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val original = Set("{ [i] : 0 <= i < 4 }")

val named = original.setTupleName("Index")
val originalIsStillUsable: Boolean = original.isBounded
val namedIsStillUsable: Boolean = named.isBounded
```

## Enums are Scala enums

Enum arguments and ordinary enum results use Scala enum values. Failures are
reported as `IslError`, rather than appearing as extra enum values.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val expression = AstExpr.fromVal(Val(1))

val expressionType: AstExprType = expression.`type`
val setDimensions: Int =
  Set("{ [x, y] }").dim(DimType.IslDimSet)
```
