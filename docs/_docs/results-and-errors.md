---
title: Results and errors
---

# Results and errors

ScalaISL uses familiar Scala result types for ordinary calls and reports
failures consistently as `IslError`.

## Predicates return Boolean

Predicates return `true` or `false`. A failed predicate throws `IslError`; it is
never mistaken for `false`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [i] : 0 <= i < 5 }")

val bounded: Boolean = set.isBounded
val empty: Boolean = set.isEmpty
```

## Status operations return Unit

An operation that only reports completion returns `Unit`; failure throws.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [i] : 0 <= i < 3 }")

val completed: Unit = set.foreachPoint(_ => ())
```

The callback returns `Unit` as well. A callback reports failure by throwing.

## Sizes are ordinary integers

Sizes are exposed as `Int`. A failure throws before an invalid size can reach
user code.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [x, y] : x >= 0 and y >= 0 }")

val dimensions: Int = set.dim(DimType.Set)
val pieces: Int = set.nBasicSet
```

## Option means documented absence

`Option` represents a documented optional answer, not a general failure. For
example, an AST node may simply have no annotation.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val node = AstNodeUser(AstExpr.fromVal(Val(1)))

val annotation: Option[Id] = node.annotation
```

## Failures carry useful diagnostics

`IslError` reports the error category, message, source location when available,
and the operation that failed. Catch it where recovery is useful; let it
propagate otherwise.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val parsed: Either[IslError, Set] =
  try Right(Set("not an ISL set"))
  catch case error: IslError => Left(error)

val category: Option[IslErrorKind] = parsed.left.toOption.map(_.kind)
val message: Option[String] = parsed.left.toOption.flatMap(_.nativeMessage)
```

## Callbacks report failure by throwing

Callbacks return `Unit`, or `Boolean` when ISL asks for a decision. They have
no error value. An exception thrown by a callback stops the operation: ISL
receives its error value, and the operation rethrows the exception itself
rather than an `IslError`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val stopped: Either[Throwable, Unit] =
  try Right(Set("{ [i] : 0 <= i < 3 }").foreachPoint(_ => throw IllegalStateException("stop")))
  catch case failure: IllegalStateException => Left(failure)
```

To stop a traversal early without a failure, use `scala.util.boundary`. ISL
sees an aborted traversal; Scala sees an ordinary early return.

```scala
import com.github.papychacal.isl.*
import scala.util.boundary
import scala.util.boundary.break

given Ctx = Ctx()

val firstLarge: Option[Point] = boundary {
  Set("{ [i] : 0 <= i < 100 }").foreachPoint { point =>
    if point.coordinateVal(DimType.Set, 0).numSi > 5 then break(Some(point))
  }
  None
}
```
