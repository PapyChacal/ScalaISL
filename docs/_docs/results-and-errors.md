---
title: Results and errors
---

# Results and errors

ISL uses several C result conventions. ScalaISL translates each one according
to the information it carries, leaving ordinary call sites free of sentinel
checks.

## Predicates return Boolean

An `isl_bool` result is `true` or `false` when the call succeeds. Its native
error sentinel throws `IslError`; it is never mistaken for `false`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [i] : 0 <= i < 5 }")

val bounded: Boolean = set.isBounded
val empty: Boolean = set.isEmpty
```

## Status operations return Unit

An `isl_stat` result carries no information beyond success or failure. A
successful call therefore returns `Unit`; failure throws.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [i] : 0 <= i < 3 }")

val completed: Unit = set.foreachPoint(
  (_, _) => IslStat.Ok,
  null
)
```

The callback returns `IslStat` because it is reporting a status back to C. The
outer Scala operation still returns `Unit`.

## Sizes are ordinary integers

An `isl_size` success value is exposed as `Int`. The `-1` error sentinel throws
before it reaches user code.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [x, y] : x >= 0 and y >= 0 }")

val dimensions: Int = set.dim(DimType.IslDimSet)
val pieces: Int = set.nBasicSet
```

## Option means documented absence

`Option` is reserved for operations where a null pointer is a valid answer,
not a general representation of failure. For example, an AST node may simply
have no annotation.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val node = AstNode(AstExpr.fromVal(Val(1)))

val annotation: Option[Id] = node.annotation
```

## Failures carry ISL diagnostics

`IslError` reports the error category, message, native source location when
available, and the symbol that failed. Catch it where recovery is useful; let
it propagate otherwise.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val parsed: Either[IslError, Set] =
  try Right(Set("not an ISL set"))
  catch case error: IslError => Left(error)

val category: Option[IslErrorKind] = parsed.left.toOption.map(_.kind)
val message: Option[String] = parsed.left.toOption.flatMap(_.nativeMessage)
```

## Callback results keep the C convention

Callbacks are the deliberate boundary exception. A callback returning
`IslBool` or `IslStat` may explicitly report `Error` to the surrounding native
operation.

```scala
import com.github.papychacal.isl.*
import jnr.ffi.Pointer

val keep: (Set, Pointer) => IslBool = (_, _) => IslBool.True
val visit: (Point, Pointer) => IslStat = (_, _) => IslStat.Ok
```
