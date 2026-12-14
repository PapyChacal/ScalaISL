package com.github.papychacal.isl

import com.github.papychacal.isl.unsafe.Pointers

/** Scala values attached to identifiers, as ISL's C++ bindings attach a `std::any`. */
class IdSuite extends IslSuite:
  private final case class Statement(name: String, depth: Int)

  islTest("an identifier carries any Scala value") {
    val statement = Statement("S0", 2)
    assertEquals(Id("S0", statement).user, Some(statement))
    assertEquals(Id("n", 42).user, Some(42))
    assertEquals(Id("empty", null).user, Some(null))
    Id("S0", statement).user match
      case Some(Statement(name, depth)) => assertEquals((name, depth), ("S0", 2))
      case other => fail(s"expected a statement, got $other")
  }

  islTest("identifiers parsed from text or made by ISL carry no value") {
    assertEquals(Id("x").user, None)
    AstBuild().nodeFromScheduleMap(UnionMap("{ S[i] -> [i] : 0 <= i < 4 }")) match
      case loop: AstNodeFor => loop.iterator match
        case AstExprId(iterator) => assertEquals(iterator.user, None)
        case other => fail(s"expected an identifier, got $other")
      case other => fail(s"expected a loop, got $other")
  }

  islTest("a value travels with its identifier through ISL objects") {
    val statement = Statement("S", 1)
    val set = Set("{ [i] : 0 <= i < 4 }").setTupleId(Id("S", statement))
    collectGarbage()
    Set("{ [i] : 0 <= i < 2 }").isEmpty // runs queued releases: the set still holds the identifier
    assertEquals(set.tupleId.user, Some(statement))
    assertEquals(set.tupleId.name, "S")
  }

  islTest("a value is released once ISL frees its identifier") {
    // ISL calls the identifier's free function, which drops the value: nothing else refers to it.
    def attach(): java.lang.ref.WeakReference[Statement] =
      val statement = Statement("T", 0)
      assertEquals(Id("transient", statement).user, Some(statement))
      java.lang.ref.WeakReference(statement)
    val value = attach()
    eventually(value.get == null, Set("{ [i] : 0 <= i < 2 }").isEmpty)
  }

  islTest("a user pointer set by C code reads as no value") {
    val raw = unsafe.ISLLibrary0.isl_id_alloc(summon[Ctx].handle.pointer, "c", Pointers.fromAddress(0x1234L))
    val id = Id.owned(raw)
    assertEquals(Pointers.address(unsafe.ISLLibrary0.isl_id_get_user(id.handle.pointer)), 0x1234L)
    assertEquals(id.user, None)
  }
