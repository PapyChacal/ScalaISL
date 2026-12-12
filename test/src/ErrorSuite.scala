package com.github.papychacal.isl

class ErrorSuite extends IslSuite:
  islTest("invalid input throws IslError with native diagnostics") {
    val error = intercept[IslError](BasicSet("this is not an ISL set"))
    assertEquals(error.kind, IslErrorKind.Invalid)
    assertEquals(error.nativeSymbol, "isl_basic_set_read_from_str")
    assert(error.nativeMessage.exists(_.nonEmpty), error.nativeMessage)
    assert(error.getMessage.startsWith("isl_basic_set_read_from_str failed (Invalid)"), error.getMessage)
  }

  islTest("an error does not leak into later calls on the same context") {
    intercept[IslError](Set("not an ISL set"))
    val set = Set("{ [i] : 0 <= i < 3 }")
    assert(!set.isEmpty)
    assertEquals(set.countVal.numSi, 3L)
  }

  islTest("a callback returning Error stops traversal and throws") {
    var visited = 0
    val error = intercept[IslError](
      Set("{ [i] : 0 <= i < 10 }").foreachPoint { _ =>
        visited += 1
        IslStat.Error
      }
    )
    assertEquals(visited, 1)
    assertEquals(error.nativeSymbol, "isl_set_foreach_point")
    assertEquals(error.kind, IslErrorKind.MissingNativeDiagnostic)
  }

  islTest("an exception thrown by a callback stops traversal and reaches the caller") {
    val failure = RuntimeException("stop")
    var visited = 0
    val thrown = intercept[RuntimeException](
      Set("{ [i] : 0 <= i < 10 }").foreachPoint { _ =>
        visited += 1
        throw failure
      }
    )
    assert(thrown eq failure, thrown)
    assertEquals(visited, 1)
    assertEquals(Set("{ [i] : 0 <= i < 3 }").countVal.numSi, 3L)
  }

  islTest("absent optional results are None, not errors") {
    val node = AstNode(AstExpr.fromVal(Val(1)))
    assertEquals(node.annotation, None)
  }
