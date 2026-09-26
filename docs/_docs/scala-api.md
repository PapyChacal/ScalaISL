---
title: Scala API conventions
---

# Scala API conventions

The public API follows a few predictable rules. The aim is to let Scala code
read naturally without hiding the underlying ISL operation.

## One contextual ISL context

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

C constructors become companion methods, with the most direct constructor
usually named `apply`. C functions whose first argument is an ISL object become
methods on that object.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val left = Set("{ [i] : 0 <= i < 8 }")
val right = Set("{ [i] : 4 <= i < 12 }")

val overlap: Set = left.intersect(right)
val combined: Set = left.union(right)
val simplified: Set = combined.coalesce
```

Overloads remain overloads, so the Scala type system selects the appropriate
native operation from the argument types.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val parsed: Id = Id("identifier")
val allocated: Id = Id("identifier", null)
```

## Scala-shaped names

An unambiguous C `get_*` prefix is omitted. Parameterless queries omit empty
parentheses, and `to_str` overrides `toString`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [x, y] : x >= 0 and y >= 0 }")

val dimensions: Int = set.dim(DimType.IslDimSet)
val bounded: Boolean = set.isBounded
val rendered: String = set.toString
```

If removing `get` would create a signature collision, the generated method
keeps it. This makes collisions visible instead of silently dropping an API.

```scala
import com.github.papychacal.isl.*

def copiedChild(node: ScheduleNode): ScheduleNode =
  node.getChild(0)
```

## Transformations preserve their inputs

ISL often marks an argument as consumed. ScalaISL copies such arguments before
the call, presenting a value-style API in which the original wrapper remains
usable. Methods named `set...` therefore return an updated value rather than
mutating through Scala assignment syntax.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val original = Set("{ [i] : 0 <= i < 4 }")

val named = original.setTupleName("Index")
val originalIsStillUsable: Boolean = original.isBounded
val namedIsStillUsable: Boolean = named.isBounded
```

## C enums become Scala enums

Enum arguments and ordinary enum results use Scala enum values. Error sentinel
members are not exposed as domain values; a native error is handled as an
`IslError` instead.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val expression = AstExpr.fromVal(Val(1))

val expressionType: AstExprType = expression.`type`
val setDimensions: Int =
  Set("{ [x, y] }").dim(DimType.IslDimSet)
```
