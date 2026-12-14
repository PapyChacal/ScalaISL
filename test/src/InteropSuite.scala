package com.github.papychacal.isl

import com.github.papychacal.isl.unsafe.Pointers

/** Values crossing the native boundary: pointers and C strings. */
class InteropSuite extends IslSuite:
  islTest("a null pointer argument reaches ISL as the null address") {
    // FFM rejects a null MemorySegment; the raw layer maps it. ISL accepts NULL for this optional output.
    assertEquals(Map("{ [i] -> [i + 1] }").transitiveClosure(null).toString, "{ [i] -> [o0] : o0 > i }")
    assertEquals(Map("{ [i] -> [i + 1] }").transitiveClosure(Pointers.Null).toString, "{ [i] -> [o0] : o0 > i }")
  }

  islTest("a pointer argument is passed through unchanged") {
    val raw = unsafe.ISLLibrary0.isl_id_alloc(summon[Ctx].handle.pointer, "x", Pointers.fromAddress(0x1234L))
    assertEquals(Pointers.address(unsafe.ISLLibrary0.isl_id_get_user(Id.owned(raw).handle.pointer)), 0x1234L)
  }

  islTest("a null string argument and a null string result are both null") {
    val anonymous = Id(null: String, "a value")
    assertEquals(anonymous.name, null)
  }

  islTest("strings round-trip as UTF-8, including the empty string") {
    for text <- Seq("", "S", "a b", "ϕ_é∀", "日本") do
      assertEquals(Id(text, null).name, text)
  }

  islTest("a borrowed string is not freed by reading it") {
    val id = Id("kept", null)
    for _ <- 1 to 1000 do assertEquals(id.name, "kept")
    assert(id.toString.contains("kept"), id.toString)
  }

  islTest("an owned string is decoded before it is freed") {
    val set = Set("{ [i] : 0 <= i < 3 }")
    val first = set.toString
    for _ <- 1 to 1000 do assertEquals(set.toString, first)
    assert(Set(first).isEqual(set))
  }
