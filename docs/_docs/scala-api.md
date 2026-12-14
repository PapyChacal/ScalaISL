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

A constructor whose only argument is the context still takes empty
parentheses. The context can also be passed explicitly.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()

val build: AstBuild = AstBuild()
val options: AstPrintOptions = AstPrintOptions()

val other = Ctx()
val buildInOther: AstBuild = AstBuild()(using other)
```

## Scala-shaped names

Query names omit an unnecessary `get` prefix. Parameterless queries omit empty
parentheses, and text conversion uses `toString`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val set = Set("{ [x, y] : x >= 0 and y >= 0 }")

val dimensions: Int = set.dim(DimType.Set)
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

Case names drop the C prefix: `isl_ast_node_for` is `AstNodeType.For`.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val expression = AstExpr.fromVal(Val(1))
val expressionType: AstExprType = expression.`type`

def describe(node: AstNode): String = node.`type` match
  case AstNodeType.For => "loop"
  case AstNodeType.If => "condition"
  case AstNodeType.Block | AstNodeType.Mark | AstNodeType.User => "other"
```

When ISL gives two names to one value, the first name is the enum case and the
other is an alias of it. `DimType.Set` is `DimType.Out`, so either name works
as an argument and in a pattern, and a match listing either one is exhaustive.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val setDimensions: Int = Set("{ [x, y] }").dim(DimType.Set)

def role(dimension: DimType): String = dimension match
  case DimType.Set => "set or output"
  case DimType.In => "input"
  case DimType.Param => "parameter"
  case DimType.Cst | DimType.Div | DimType.All => "other"
```

## Narrower types convert to wider ones

ISL declares some types usable as others: a point is a basic set, a basic set
is a set, and a set is a union set. Maps and affine expressions have similar
chains. A value of the narrower type converts implicitly wherever the wider one
is expected: as an argument, or as a value with a declared type. Conversions
chain, so a point is usable as a union set, and they copy, so the original
value stays usable.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val statements = UnionSet("{ A[i] : 0 <= i < 10; B[j] : 0 <= j < 3 }")
val window = Set("{ A[i] : 5 <= i < 20 }")

val clipped: UnionSet = statements.intersect(window)
val point: Point = window.samplePoint
val pointAsUnion: UnionSet = point
val shifted: PwAff = PwAff("{ [i] -> [(2i)] }").add(Aff("{ [i] -> [(i + 1)] }"))
```

Conversions go one way: a union set is not a set.

A narrower type also offers every method of its wider types, as ISL's C++
bindings do. The value converts itself first, so `window.union(statements)`
returns a union set. Its own methods take precedence; among wider types
offering the same method, the nearest wins, then the one ISL declares first.

When several overloads accept an argument, Scala picks the one whose parameter
type is the narrowest: `point.union(point)` uses `union(BasicSet)` and returns
a `Set`. A few calls among affine expressions have no narrowest choice, because
an argument converts to two types neither of which converts to the other: a
`UnionPwAff` is usable both as a `UnionPwMultiAff` and as a
`MultiUnionPwAff`. Scala rejects such a call as ambiguous; name the type you
want through the expected type or the argument's type.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val statements = UnionSet("{ A[i] : 0 <= i < 10; B[j] : 0 <= j < 3 }")
val window = Set("{ A[i] : 5 <= i < 20 }")
val merged: UnionSet = window.union(statements)
val single: Set = window.samplePoint.union(window.samplePoint)

val offset = MultiAff("{ [i] -> [(i)] }")
val scaled = UnionPwAff("{ [i] -> [(2i)] }")
val sum: UnionPwMultiAff = offset.add(scaled)
val tupleSum = offset.add(scaled: MultiUnionPwAff)
```

## Lists are Scala sequences

Each ISL list type, such as `SetList` or `AstExprList`, is an immutable
`IndexedSeq` of its elements. Scala's collection methods replace ISL's list
callbacks: `foreach`, `map` and `forall` instead of `isl_*_list_foreach`,
`isl_*_list_map` and `isl_*_list_every`; `length` and `size` give
`isl_*_list_size`. Scala's methods are as fast as ISL's: both copy each element
once. ISL's own operations, such as `reverse`, `sort` and `concat`, still return
ISL lists; Scala's return Scala collections.

`SetList.from(values)` builds a list from any Scala collection in linear time.
A Scala collection also converts to a list wherever one is expected. Its
elements convert too: a `List[Aff]` passes as a `PwAffList`. The list takes
the context of its first element. An empty collection takes the given
context, so building a list needs a `given Ctx` in scope even when the
collection is not empty.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val statements = UnionSet("{ A[i] : 0 <= i < 10; B[j] : 0 <= j < 3 }")
for set <- statements.setList do println(set)
val bounded: Boolean = statements.setList.forall(_.isBounded)
val coalesced: SetList = SetList.from(statements.setList.map(_.coalesce))

val space = MultiPwAff("{ [i] -> [i, 2i] }").space
val pair = MultiPwAff(space, List(Aff("{ [i] -> [(i)] }"), Aff("{ [i] -> [(2i)] }")))
val call = AstExpr.fromId(Id("f")).call(Vector(AstExpr.fromVal(Val(1))))
```

Lists keep reference equality, like every ISL object, rather than `Seq`'s
elementwise equality.

## Identifiers carry Scala values

`Id(name, user)` attaches any Scala value to an identifier, as ISL's C++
bindings attach a `std::any`. `id.user` returns it, or `None` for identifiers
parsed by `Id(str)`, made by ISL (such as the iterators of generated loops), or
whose user pointer was set by C code. The value travels with the identifier
through ISL objects and stays reachable until ISL frees the identifier.

```scala
import com.github.papychacal.isl.*

final case class Statement(name: String, depth: Int)

given Ctx = Ctx()
val domain = Set("{ [i] : 0 <= i < 10 }").setTupleId(Id("S0", Statement("S0", 1)))
val statement: Option[Statement] = domain.tupleId.user.collect { case s: Statement => s }
```

## AST and schedule nodes are class hierarchies

ISL tells the kinds of AST expressions, AST nodes and schedule nodes apart at
run time. Each kind is a subclass, named after ISL's name for it:
`isl_ast_node_for` is `AstNodeFor`, and `isl_ast_expr_op_add` is
`AstExprOpAdd`. Objects returned by ISL, including callback arguments, are
instances of their subclass. The base classes are sealed, so a match over the
subclasses is checked for exhaustiveness.

Methods specific to one kind live on its subclass: `AstNodeFor.body` rather
than a `forGetBody` that fails on other nodes. Constructors of one kind return
that kind.

```scala
import com.github.papychacal.isl.*

given Ctx = Ctx()
val tree: AstNode = AstBuild().nodeFromScheduleMap(UnionMap("{ S[i] -> [i] : 0 <= i < 10 }"))

def statements(node: AstNode): Int = node match
  case loop: AstNodeFor => statements(loop.body)
  case branch: AstNodeIf => statements(branch.thenNode) + branch.elseNode.fold(0)(statements)
  case block: AstNodeBlock => block.children.map(statements).sum
  case mark: AstNodeMark => statements(mark.node)
  case _: AstNodeUser => 1

val user: AstNodeUser = AstNodeUser(AstExpr.fromVal(Val(0)))
```

AST expressions also have extractors. `AstExprId` and `AstExprInt` match their
identifier and value, `AstExprOp` matches its operator type and arguments, and
each operator matches its arguments as a sequence. ISL decides the number of
arguments at run time, so an operator pattern such as `AstExprOpAdd(left, right)`
is checked when it runs, not when it compiles.

```scala
import com.github.papychacal.isl.*

def render(expr: AstExpr): String = expr match
  case AstExprId(id) => id.name
  case AstExprInt(value) => value.toString
  case AstExprOpAdd(left, right) => s"(${render(left)} + ${render(right)})"
  case AstExprOpMin(args*) => args.map(render).mkString("min(", ", ", ")")
  case AstExprOp(opType, args) => s"$opType${args.map(render).mkString("(", ", ", ")")}"
```

Schedule nodes follow the same rule: `ScheduleNode.fromDomain` returns a
`ScheduleNodeDomain`, and band operations are methods of `ScheduleNodeBand`.
When a subclass method has the same Scala name as a different base-class method,
the subclass method keeps its `get` prefix. `ScheduleNodeDomain.getDomain` is
the domain node's own domain; `ScheduleNode.domain` is the set of statement
instances reaching any node.
