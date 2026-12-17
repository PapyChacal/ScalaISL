package com.github.papychacal.isl

class LifetimeSuite extends IslSuite:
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

  islTest("callback arguments ISL keeps can be retained after their owner is released") {
    // `everySet` passes each set as __isl_keep: the union set still owns it. The closure receives its own reference.
    def retain(): List[Set] =
      val kept = scala.collection.mutable.ListBuffer.empty[Set]
      UnionSet("{ A[i] : 0 <= i < 3; B[j] : 0 <= j < 2 }").everySet { set => kept += set; true }
      kept.toList
    val kept = retain()
    // Release the union set: only the retained references keep its sets alive.
    collectGarbage()
    Set("{ [i] : 0 <= i < 2 }").isEmpty
    collectGarbage()
    assertEquals(kept.map(_.toString).sorted, List("{ A[i] : 0 <= i <= 2 }", "{ B[j] : 0 <= j <= 1 }"))
  }

  islTest("callback arguments ISL hands over are released once unreachable") {
    // `foreachBasicSet` passes each basic set as __isl_take: its wrapper owns it and releases it.
    val set = Set("{ [i] : 0 <= i < 3 or 10 <= i < 13 or 20 <= i < 23 }")
    collectGarbage()
    set.isEmpty // runs queued releases
    set.foreachBasicSet(_ => ())
    awaitQueued(3)
    assertEquals(set.nBasicSet, 3)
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
    // Scala Native scans stacks conservatively. Let the allocating thread exit
    // so a stale reference cannot keep this particular dummy handle alive.
    val allocator = Thread(() => {
      NativeHandle.owned(null, _ => releasedOn.add(Thread.currentThread))
      ()
    })
    allocator.start()
    allocator.join()
    eventually(
      !releasedOn.isEmpty, {
        assert(releasedOn.isEmpty, "release ran outside an ISL call")
        Set("{ [i] : 0 <= i < 2 }").isEmpty
      }
    )
    assertEquals(releasedOn.peek(), Thread.currentThread)
  }

  islTest("an ISL call empties the release queue") {
    for i <- 0 until 200 do Set(s"{ [j] : 0 <= j < $i }")
    awaitQueued(200)
    Set("{ [i] : 0 <= i < 2 }").isEmpty
    assertEquals(NativeHandle.pendingReleases, 0)
  }

  islTest("persistent callbacks are reachable through their registration") {
    val registration = AstBuild().setBeforeEachMark((_, _) => ())
    collectGarbage()
    assert(registration.value != null)
  }
