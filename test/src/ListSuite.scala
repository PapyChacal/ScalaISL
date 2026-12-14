package com.github.papychacal.isl

import scala.compiletime.testing.typeChecks

/** ISL lists are Scala `IndexedSeq`s, and Scala collections convert to ISL lists. */
class ListSuite extends IslSuite:
  private def ints(list: ValList): List[Long] = list.map(_.numSi).toList

  islTest("a list is an IndexedSeq of its elements") {
    val list: IndexedSeq[Set] = UnionSet("{ A[i] : 0 <= i < 3; B[j] : 0 <= j < 2 }").setList
    assertEquals(list.length, 2)
    assertEquals(list.map(_.toString).sorted, Vector("{ A[i] : 0 <= i <= 2 }", "{ B[j] : 0 <= j <= 1 }"))
    assert(list.forall(!_.isEmpty))
    assert(list.exists(_.toString.startsWith("{ B")))
    var visited = 0
    for set <- list do visited += 1
    assertEquals(visited, 2)
  }

  islTest("indexing checks bounds like any IndexedSeq") {
    val list = ValList.from(Seq(Val(1), Val(2)))
    assertEquals(list(1).numSi, 2L)
    intercept[IndexOutOfBoundsException](list(2))
    intercept[IndexOutOfBoundsException](list(-1))
  }

  islTest("ISL operations keep returning ISL lists") {
    val list = ValList.from(Seq(Val(1), Val(2), Val(3)))
    val reversed: ValList = list.reverse
    assertEquals(ints(reversed), List(3L, 2L, 1L))
    val sorted: ValList = reversed.sort((a, b) => (a.numSi - b.numSi).toInt)
    assertEquals(ints(sorted), List(1L, 2L, 3L))
    // Scala's operations return Scala collections.
    val doubled: IndexedSeq[Long] = list.map(_.numSi * 2)
    assertEquals(doubled, Vector(2L, 4L, 6L))
  }

  islTest("lists keep reference equality, like every ISL object") {
    val list = ValList.from(Seq(Val(1)))
    assert(list == list)
    assertEquals(list.hashCode, System.identityHashCode(list))
    assert(list != list.copy)
    assert(list != ValList.from(Seq(Val(1))))
    assert(list != Vector(list(0)))
  }

  islTest("from builds a list in order, with the given context only when empty") {
    assertEquals(ints(ValList.from(1L to 5L map (Val(_)))), List(1L, 2L, 3L, 4L, 5L))
    assertEquals(ints(ValList(Seq(Val(7), Val(8)))), List(7L, 8L))
    assertEquals(ints(ValList.from(Iterator(Val(9)))), List(9L))
    val empty = SetList.from(Nil)
    assert(empty.isEmpty)
    assertEquals(empty.ctx.handle.pointer, summon[Ctx].handle.pointer)
  }

  islTest("from builds long lists in linear time") {
    // Through the public `add`, each step copies the list and ISL duplicates it: quadratic.
    val list = ValList.from((1 to 20000).map(Val(_)))
    assertEquals(list.length, 20000)
    assertEquals(list(19999).numSi, 20000L)
  }

  islTest("an exception while building a list reaches the caller and leaves ISL usable") {
    val failure = IllegalStateException("no element")
    def elements: Iterator[Val] = Iterator(Val(1)) ++ Iterator(throw failure)
    val thrown = intercept[IllegalStateException](ValList.from(elements))
    assert(thrown eq failure)
    assertEquals(ints(ValList.from(Seq(Val(2)))), List(2L))
  }

  islTest("a Scala collection is accepted wherever a list is expected") {
    val space = MultiAff("{ [i] -> [i, 2i] }").space
    val affs = List(Aff("{ [i] -> [(i)] }"), Aff("{ [i] -> [(2i)] }"))
    assertEquals(MultiAff(space, affs).toString, "{ [i] -> [(i), (2i)] }")
    val f = AstExpr.fromId(Id("f"))
    assertEquals(f.call(Vector(AstExpr.fromVal(Val(1)), AstExpr.fromVal(Val(2)))).toCStr, "f(1, 2)")
  }

  islTest("elements convert to the list's element type") {
    // `Aff` converts to `PwAff`, so a List[Aff] passes as a PwAffList.
    val space = MultiPwAff("{ [i] -> [i, 2i] }").space
    val affs = List(Aff("{ [i] -> [(i)] }"), Aff("{ [i] -> [(2i)] }"))
    assertEquals(MultiPwAff(space, affs).toString, "{ [i] -> [(i), (2i)] }")
    // Subclasses are stored as they are.
    val x: AstExprId = AstExpr.fromId(Id("x")) match
      case id: AstExprId => id
      case other => fail(s"expected an identifier, got $other")
    assertEquals(AstExpr.fromId(Id("g")).call(List(x)).toCStr, "g(x)")
  }

  islTest("an empty collection takes the given context") {
    val space = Set("{ [] }").space
    assertEquals(MultiVal(space, Nil).toString, "{ [] }")
  }

  // Outside `islTest`, no context is given.
  private val convertsWithoutContext =
    typeChecks("(space: Space, affs: List[Aff]) => MultiAff(space, affs)")
  private val convertsWithContext =
    typeChecks("(space: Space, affs: List[Aff]) => { given Ctx = space.ctx; MultiAff(space, affs) }")

  test("converting a collection requires a context in scope") {
    assert(!convertsWithoutContext)
    assert(convertsWithContext)
  }

  test("ISL's list callbacks are replaced by the Seq methods") {
    assert(!typeChecks("(list: SetList) => list.every(_ => true)"))
    assert(typeChecks("(list: SetList) => list.forall(_ => true)"))
    assert(typeChecks("(list: SetList) => { val mapped: IndexedSeq[Set] = list.map(identity) }"))
    assert(typeChecks("(list: SetList) => { val n: Int = list.size }"))
  }
