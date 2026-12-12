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

  /** Collect garbage until the cleaner has queued at least `count` releases. */
  private def awaitQueued(count: Int): Unit =
    var attempts = 0
    while NativeHandle.pendingReleases < count && attempts < 100 do
      collectGarbage()
      attempts += 1
    assert(NativeHandle.pendingReleases >= count, s"only ${NativeHandle.pendingReleases} releases queued")

  islTest("releases run on the thread calling ISL, not the cleaner thread") {
    val releasedOn = java.util.concurrent.ConcurrentLinkedQueue[Thread]()
    def drop(): Unit =
      NativeHandle.owned(null, _ => releasedOn.add(Thread.currentThread))
      ()
    drop()
    // Scala Native scans stacks conservatively, so this handle may survive a few collections.
    var attempts = 0
    while releasedOn.isEmpty && attempts < 100 do
      collectGarbage()
      assert(releasedOn.isEmpty, "release ran outside an ISL call")
      Set("{ [i] : 0 <= i < 2 }").isEmpty
      attempts += 1
    assertEquals(releasedOn.peek(), Thread.currentThread)
  }

  islTest("an ISL call empties the release queue") {
    for i <- 0 until 200 do Set(s"{ [j] : 0 <= j < $i }")
    awaitQueued(200)
    Set("{ [i] : 0 <= i < 2 }").isEmpty
    assertEquals(NativeHandle.pendingReleases, 0)
  }

  islTest("persistent callbacks are reachable through their registration") {
    val registration = AstBuild.apply.setBeforeEachMark((_, _) => IslStat.Ok)
    collectGarbage()
    assert(registration.value != null)
  }
