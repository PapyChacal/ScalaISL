package com.github.papychacal.isl

import scala.util.boundary
import scala.util.boundary.break

/** Callbacks of every native shape, and their failure paths, through real ISL calls. */
class CallbackSuite extends IslSuite:
  private def values(list: ValList): List[Long] = list.map(_.numSi).toList

  private def valList(elements: Long*)(using Ctx): ValList =
    elements.tail.foldLeft(ValList(Val(elements.head)))((list, element) => list.add(Val(element)))

  private val schedule = "{ S[i] -> [i] : 0 <= i < 4 }"

  islTest("nested traversals keep independent registrations") {
    val outer = Set("{ [i] : 0 <= i < 3 }")
    val inner = Set("{ [j] : 0 <= j < 4 }")
    var pairs = 0
    outer.foreachPoint { _ =>
      inner.foreachPoint(_ => pairs += 1)
    }
    assertEquals(pairs, 12)
  }

  islTest("an ISL error inside a callback reaches the caller as that error") {
    val error = intercept[IslError](
      Set("{ [i] : 0 <= i < 3 }").foreachPoint(_ => Set("not a set"))
    )
    assertEquals(error.nativeSymbol, "isl_set_read_from_str")
    assertEquals(error.kind, IslErrorKind.Invalid)
    assert(Set("{ [i] : 0 <= i < 3 }").isBounded)
  }

  islTest("a failed assertion inside a callback fails like any other") {
    val thrown = intercept[munit.FailException](
      Set("{ [i] : 0 <= i < 3 }").foreachPoint { _ =>
        fail("inside a callback")
      }
    )
    assert(thrown.getMessage.contains("inside a callback"), thrown.getMessage)
  }

  islTest("a callback receiving an enum value") {
    // ISL reports only operations printed through macros: min, max and fdiv_q.
    val tree = AstBuild().nodeFromScheduleMap(UnionMap("{ S[i, j] -> [i, j] : 0 <= i < 10 and 0 <= j <= i and j < 5 }"))
    val seen = List.newBuilder[AstExprOpType]
    tree.foreachAstExprOpType(opType => seen += opType)
    assertEquals(seen.result(), List(AstExprOpType.Min))
  }

  islTest("boundary and break stop a traversal early and return a value") {
    var visited = 0
    val firstAboveFive: Option[Long] = boundary {
      Set("{ [i] : 0 <= i < 100 }").foreachPoint { point =>
        visited += 1
        if coordinate(point, 0) > 5 then break(Some(coordinate(point, 0)))
      }
      None
    }
    assertEquals(firstAboveFive, Some(6L))
    assertEquals(visited, 7)
    // Stopping leaves no error behind: the context and later callbacks work as usual.
    assertEquals(points(Set("{ [i] : 0 <= i < 3 }"))(coordinate(_, 0)), List(0L, 1L, 2L))
  }

  islTest("break also leaves a Boolean callback") {
    var tested = 0
    val result: String = boundary {
      UnionSet("{ A[i] : i = 1; B[i] : i = 2; C[i] : i = 3 }").everySet { _ =>
        tested += 1
        if tested == 2 then break("stopped")
        true
      }
      "not stopped"
    }
    assertEquals(result, "stopped")
    assertEquals(tested, 2)
  }

  islTest("a Boolean callback result is a decision: false skips the children of an AST node") {
    val tree = AstBuild().nodeFromScheduleMap(UnionMap("{ S[i, j] -> [i, j] : 0 <= i < 4 and 0 <= j < 4 }"))
    def visit(descend: Boolean): List[AstNodeType] =
      val seen = List.newBuilder[AstNodeType]
      tree.foreachDescendantTopDown { node =>
        seen += node.`type`
        descend
      }
      seen.result()
    assertEquals(visit(descend = true), List(AstNodeType.For, AstNodeType.For, AstNodeType.User))
    assertEquals(visit(descend = false), List(AstNodeType.For))
  }

  islTest("a callback returning a Boolean decision") {
    val union = UnionSet("{ A[i] : 0 <= i < 3; B[j] : 0 <= j < 2 }")
    assert(union.everySet(set => !set.isEmpty))
    assert(!union.everySet(_.toString.startsWith("{ A")))
  }

  /** A `for` loop over `i` around one user statement: two AST nodes. */
  private def loop(using Ctx): AstNode = AstBuild().nodeFromScheduleMap(UnionMap("{ S[i] -> [i] : 0 <= i < 4 }"))

  islTest("a callback returning new objects transfers them to ISL") {
    val tree = loop
    val mapped = tree.mapDescendantBottomUp(_.setAnnotation(Id("visited")))
    collectGarbage()
    Set("{ [i] : 0 <= i < 2 }").isEmpty // runs queued releases
    assertEquals(mapped.annotation.map(_.name), Some("visited"))
    assertEquals(tree.annotation, None)
  }

  islTest("a callback returning its argument keeps it valid on both sides") {
    val tree = loop
    val mapped = tree.mapDescendantBottomUp(identity)
    collectGarbage()
    Set("{ [i] : 0 <= i < 2 }").isEmpty
    assertEquals(mapped.toString, tree.toString)
  }

  islTest("objects received by a mapping callback can be retained after the call") {
    val retained = List.newBuilder[AstNode]
    loop.mapDescendantBottomUp { node =>
      retained += node
      node
    }
    collectGarbage()
    Set("{ [i] : 0 <= i < 2 }").isEmpty
    assertEquals(retained.result().map(_.`type`), List(AstNodeType.User, AstNodeType.For))
  }

  islTest("an exception in an object-returning callback reaches the caller") {
    val failure = IllegalArgumentException("no node")
    val tree = loop
    val thrown = intercept[IllegalArgumentException](tree.mapDescendantBottomUp(_ => throw failure))
    assert(thrown eq failure)
    assertEquals(tree.`type`, AstNodeType.For)
  }

  islTest("two callbacks in one call each reach their own closure") {
    val list = valList(3, 1, 2)
    val separate = List.newBuilder[List[Long]]
    list.foreachScc((_, _) => false, component => separate += values(component))
    assertEquals(separate.result().flatten.sorted, List(1L, 2L, 3L))
    assertEquals(separate.result().map(_.size), List(1, 1, 1))

    val together = List.newBuilder[List[Long]]
    list.foreachScc((_, _) => true, component => together += values(component))
    assertEquals(together.result().map(_.sorted), List(List(1L, 2L, 3L)))
  }

  islTest("an exception in the first of two callbacks reaches the caller") {
    val failure = IllegalStateException("follows")
    val thrown = intercept[IllegalStateException](
      valList(1, 2).foreachScc((_, _) => throw failure, _ => ())
    )
    assert(thrown eq failure)
  }

  islTest("a persistent callback runs during a later call and may return its argument") {
    var domains = 0
    val registration = AstBuild().setAtEachDomain { (node, _) =>
      domains += 1
      node
    }
    val tree = registration.value.nodeFromScheduleMap(UnionMap(schedule))
    collectGarbage()
    Set("{ [i] : 0 <= i < 2 }").isEmpty
    assertEquals(domains, 1)
    assert(tree.toString.contains("id: S"), tree.toString)
  }

  islTest("an exception in a persistent callback reaches the call that invoked it") {
    val failure = IllegalStateException("domain")
    val registration = AstBuild().setAtEachDomain((_, _) => throw failure)
    val thrown = intercept[IllegalStateException](registration.value.nodeFromScheduleMap(UnionMap(schedule)))
    assert(thrown eq failure)
  }

  islTest("a persistent callback whose registration was collected fails cleanly") {
    def configure(): AstBuild = AstBuild().setAtEachDomain((node, _) => node).value
    val build = configure()
    var failure: Option[IllegalStateException] = None
    eventually(
      failure.nonEmpty,
      try build.nodeFromScheduleMap(UnionMap(schedule))
      catch case error: IllegalStateException => failure = Some(error)
    )
    assert(failure.get.getMessage.contains("no longer reachable"), failure.get.getMessage)
  }
