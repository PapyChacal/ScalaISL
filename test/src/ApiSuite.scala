package com.github.papychacal.isl

/** Naming and calling conventions of the generated Scala API. */
class ApiSuite extends IslSuite:
  islTest("C long preserves the sign of negative values") {
    assertEquals(Val(-1234567L).toString, "-1234567")
    assertEquals(Val("-1234567").numSi, -1234567L)
  }

  islTest("unsigned long preserves the high bit of a 32-bit value") {
    val limit = 0xffffffffL
    assertEquals(Val.intFromUi(limit).toString, "4294967295")
    val ctx = summon[Ctx]
    ctx.setMaxOperations(limit)
    assertEquals(ctx.maxOperations, limit)
  }

  test("enum cases are named without the C value prefix") {
    assertEquals(DimType.values.map(_.toString).toList, List("Cst", "Param", "In", "Out", "Div", "All"))
    assertEquals(AstNodeType.values.map(_.toString).toList, List("For", "If", "Block", "Mark", "User"))
    assertEquals(AstExprType.values.map(_.toString).toList, List("Op", "Id", "Int"))
    assertEquals(AstExprOpType.Min.nativeValue, 5)
  }

  islTest("an enum result matches its short case names") {
    val tree = AstBuild().nodeFromScheduleMap(UnionMap("{ S[i] -> [i] : 0 <= i < 10 }"))
    val kind = tree.`type` match
      case AstNodeType.For => "loop"
      case AstNodeType.If | AstNodeType.Block | AstNodeType.Mark | AstNodeType.User => "other"
    assertEquals(kind, "loop")
  }

  test("an enum alias is its target, in expressions and in patterns") {
    val decoded = DimType.fromNative(DimType.Set.nativeValue)
    assert(decoded eq DimType.Out)
    // Listing the alias instead of its target keeps the match exhaustive: no warning here.
    val name = decoded match
      case DimType.Cst | DimType.Param | DimType.In | DimType.Div | DimType.All => "other"
      case DimType.Set => "set"
    assertEquals(name, "set")
    assertEquals(DimType.values.count(_ == DimType.Set), 1)
  }

  islTest("an enum alias and its target are interchangeable as arguments") {
    val set = Set("{ [x, y, z] }")
    assertEquals(set.dim(DimType.Set), 3)
    assertEquals(set.dim(DimType.Out), 3)
  }

  islTest("a constructor taking only the context is called with empty parentheses") {
    val build: AstBuild = AstBuild()
    val options: AstPrintOptions = AstPrintOptions()
    assertEquals(build.nodeFromScheduleMap(UnionMap("{ S[i] -> [i] : 0 <= i < 10 }")).`type`, AstNodeType.For)
    assert(options.copy ne options)
  }

  test("a constructor taking only the context accepts an explicit context") {
    val ctx = Ctx()
    val build = AstBuild()(using ctx)
    val tree = build.nodeFromScheduleMap(UnionMap("{ S[i] -> [i] : 0 <= i < 10 }")(using ctx))
    assertEquals(tree.`type`, AstNodeType.For)
  }
