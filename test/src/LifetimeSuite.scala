package com.github.papychacal.isl

class LifetimeSuite extends IslSuite:
  private def collectGarbage(): Unit =
    for _ <- 1 to 3 do
      System.gc()
      Thread.sleep(20)

  islTest("many short-lived values survive garbage collection") {
    var total = 0L
    for i <- 0 until 2000 do
      total += Set(s"{ [j] : 0 <= j < ${i % 7 + 1} }").coalesce.countVal.numSi
      if i % 500 == 0 then collectGarbage()
    collectGarbage()
    assertEquals(total, (0 until 2000).map(i => i % 7 + 1L).sum)
  }

  islTest("points handed to callbacks can be retained after the call") {
    val set = Set("{ [i] : 0 <= i < 50 }")
    val retained = points(set)(identity)
    collectGarbage()
    assertEquals(retained.map(coordinate(_, 0)).sorted, (0L until 50L).toList)
  }

  test("values outlive the Ctx wrapper that created them") {
    def build(): Set =
      given Ctx = Ctx()
      Set("{ [i] : 0 <= i < 6 }")
    val set = build()
    collectGarbage()
    assertEquals(set.countVal.numSi, 6L)
    assert(set.union(set).isEqual(set))
  }

  islTest("persistent callbacks are reachable through their registration") {
    val registration = AstBuild.apply.setBeforeEachMark((_, _, _) => IslStat.Ok, null)
    collectGarbage()
    assert(registration.value != null)
  }
