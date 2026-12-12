package com.github.papychacal.isl

/** Callbacks of every native shape, and their failure paths, through real ISL calls. */
class CallbackSuite extends IslSuite:
  private def values(list: ValList): List[Long] = (0 until list.size).map(list.at(_).numSi).toList

  private def valList(elements: Long*)(using Ctx): ValList =
    elements.tail.foldLeft(ValList(Val(elements.head)))((list, element) => list.add(Val(element)))

  private val schedule = "{ S[i] -> [i] : 0 <= i < 4 }"

  islTest("nested traversals keep independent registrations") {
    val outer = Set("{ [i] : 0 <= i < 3 }")
    val inner = Set("{ [j] : 0 <= j < 4 }")
    var pairs = 0
    outer.foreachPoint { _ =>
      inner.foreachPoint { _ =>
        pairs += 1
        IslStat.Ok
      }
      IslStat.Ok
    }
    assertEquals(pairs, 12)
  }

  islTest("an ISL error inside a callback reaches the caller as that error") {
    val error = intercept[IslError](
      Set("{ [i] : 0 <= i < 3 }").foreachPoint { _ =>
        Set("not a set")
        IslStat.Ok
      }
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
    val tree = AstBuild.apply.nodeFromScheduleMap(UnionMap("{ S[i, j] -> [i, j] : 0 <= i < 10 and 0 <= j <= i and j < 5 }"))
    val seen = List.newBuilder[AstExprOpType]
    tree.foreachAstExprOpType { opType =>
      seen += opType
      IslStat.Ok
    }
    assertEquals(seen.result(), List(AstExprOpType.IslAstExprOpMin))
  }

  islTest("a callback returning a Boolean decision") {
    val list = valList(1, 2, 3)
    assert(list.every(value => if value.numSi > 0 then IslBool.True else IslBool.False))
    assert(!list.every(value => if value.numSi > 1 then IslBool.True else IslBool.False))
  }

  islTest("a callback returning new objects transfers them to ISL") {
    val list = valList(1, 2, 3)
    val mapped = list.map(_.add(Val(10)))
    collectGarbage()
    Set("{ [i] : 0 <= i < 2 }").isEmpty // runs queued releases
    assertEquals(values(mapped), List(11L, 12L, 13L))
    assertEquals(values(list), List(1L, 2L, 3L))
  }

  islTest("a callback returning its argument keeps it valid on both sides") {
    val list = valList(4, 5, 6)
    val mapped = list.map(identity)
    collectGarbage()
    Set("{ [i] : 0 <= i < 2 }").isEmpty
    assertEquals(values(mapped), List(4L, 5L, 6L))
  }

  islTest("objects received by a mapping callback can be retained after the call") {
    val retained = List.newBuilder[Val]
    valList(7, 8).map { value =>
      retained += value
      value
    }
    collectGarbage()
    Set("{ [i] : 0 <= i < 2 }").isEmpty
    assertEquals(retained.result().map(_.numSi), List(7L, 8L))
  }

  islTest("an exception in an object-returning callback reaches the caller") {
    val failure = IllegalArgumentException("no value")
    val list = valList(1, 2, 3)
    val thrown = intercept[IllegalArgumentException](list.map(_ => throw failure))
    assert(thrown eq failure)
    assertEquals(values(list), List(1L, 2L, 3L))
  }

  islTest("two callbacks in one call each reach their own closure") {
    val list = valList(3, 1, 2)
    val separate = List.newBuilder[List[Long]]
    list.foreachScc((_, _) => IslBool.False, component => { separate += values(component); IslStat.Ok })
    assertEquals(separate.result().flatten.sorted, List(1L, 2L, 3L))
    assertEquals(separate.result().map(_.size), List(1, 1, 1))

    val together = List.newBuilder[List[Long]]
    list.foreachScc((_, _) => IslBool.True, component => { together += values(component); IslStat.Ok })
    assertEquals(together.result().map(_.sorted), List(List(1L, 2L, 3L)))
  }

  islTest("an exception in the first of two callbacks reaches the caller") {
    val failure = IllegalStateException("follows")
    val thrown = intercept[IllegalStateException](
      valList(1, 2).foreachScc((_, _) => throw failure, _ => IslStat.Ok)
    )
    assert(thrown eq failure)
  }

  islTest("a persistent callback runs during a later call and may return its argument") {
    var domains = 0
    val registration = AstBuild.apply.setAtEachDomain { (node, _) =>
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
    val registration = AstBuild.apply.setAtEachDomain((_, _) => throw failure)
    val thrown = intercept[IllegalStateException](registration.value.nodeFromScheduleMap(UnionMap(schedule)))
    assert(thrown eq failure)
  }

  islTest("a persistent callback whose registration was collected fails cleanly") {
    def configure(): AstBuild = AstBuild.apply.setAtEachDomain((node, _) => node).value
    val build = configure()
    var failure: Option[IllegalStateException] = None
    eventually(
      failure.nonEmpty,
      try build.nodeFromScheduleMap(UnionMap(schedule))
      catch case error: IllegalStateException => failure = Some(error)
    )
    assert(failure.get.getMessage.contains("no longer reachable"), failure.get.getMessage)
  }
