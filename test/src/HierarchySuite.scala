package com.github.papychacal.isl

import scala.compiletime.testing.typeChecks

/** Subclass hierarchies recovered from ISL's `__isl_subclass` annotations, and their extractors. */
class HierarchySuite extends IslSuite:
  private def loopNest(using Ctx): AstNode =
    AstBuild().nodeFromScheduleMap(UnionMap("{ S[i] -> [i] : 0 <= i < 10 }"))

  /** A C-like rendering using only the extractors: the example from the API feedback. */
  private def str(expr: AstExpr): String = expr match
    case AstExprId(id) => id.name
    case AstExprInt(value) => value.toString
    case AstExprOpAdd(left, right) => s"(${str(left)} + ${str(right)})"
    case AstExprOpMin(args*) => args.map(str).mkString("min(", ", ", ")")
    case AstExprOp(opType, args) => s"$opType${args.map(str).mkString("(", ", ", ")")}"

  islTest("objects returned by ISL are instances of their subclass") {
    val loop = loopNest
    assert(loop.isInstanceOf[AstNodeFor], loop.getClass)
    val body = loop.asInstanceOf[AstNodeFor].body
    assert(body.isInstanceOf[AstNodeUser], body.getClass)
    val call = body.asInstanceOf[AstNodeUser].expr
    assert(call.isInstanceOf[AstExprOpCall], call.getClass)
    assertEquals(call.`type`, AstExprType.Op)
  }

  islTest("subclass methods replace the prefixed methods of the base class") {
    val loop = loopNest match
      case loop: AstNodeFor => loop
      case other => fail(s"expected a for loop, got $other")
    assertEquals(str(loop.iterator), "c0")
    assertEquals(str(loop.init), "0")
    assertEquals(str(loop.cond), "Le(c0, 9)")
    assertEquals(str(loop.inc), "1")
    // The base class no longer offers per-kind accessors.
    assert(!typeChecks("(node: AstNode) => node.forGetBody"))
  }

  islTest("a match over the subclasses is exhaustive") {
    def kind(node: AstNode): String = node match
      case _: AstNodeFor => "for"
      case _: AstNodeIf => "if"
      case _: AstNodeBlock => "block"
      case _: AstNodeMark => "mark"
      case _: AstNodeUser => "user"
    assertEquals(kind(loopNest), "for")
  }

  islTest("leaf extractors match identifiers and integers") {
    val x = AstExpr.fromId(Id("x"))
    val one = AstExpr.fromVal(Val(1))
    x match
      case AstExprId(id) => assertEquals(id.name, "x")
      case other => fail(s"expected an identifier, got $other")
    one match
      case AstExprInt(value) => assertEquals(value.numSi, 1L)
      case other => fail(s"expected an integer, got $other")
  }

  islTest("operator extractors match by type and arguments") {
    val x = AstExpr.fromId(Id("x"))
    val sum = x.add(AstExpr.fromVal(Val(1)))
    assert(sum.isInstanceOf[AstExprOpAdd], sum.getClass)
    sum match
      case AstExprOp(AstExprOpType.Add, List(left, right)) => assertEquals((str(left), str(right)), ("x", "1"))
      case other => fail(s"expected an addition, got $other")
    sum match
      case AstExprOpAdd(left, right) => assertEquals(str(left), "x")
      case other => fail(s"expected an addition, got $other")
    assertEquals(str(sum), "(x + 1)")
    assertEquals(str(sum.le(x)), "Le((x + 1), x)")
  }

  islTest("the operator's argument count is checked by the pattern, not the type") {
    val call = loopNest.asInstanceOf[AstNodeFor].body.asInstanceOf[AstNodeUser].expr
    val shape = call match
      case AstExprOpCall(function) => s"call of ${str(function)} with no arguments"
      case AstExprOpCall(function, argument) => s"call of ${str(function)}(${str(argument)})"
      case _ => "other"
    assertEquals(shape, "call of S(c0)")
  }

  islTest("ISL's minimum expressions match with a sequence pattern") {
    val build = AstBuild()
    val tree = build.nodeFromScheduleMap(UnionMap("{ S[i, j] -> [i, j] : 0 <= i < 10 and 0 <= j <= i and j < 5 }"))
    val inner = tree.asInstanceOf[AstNodeFor].body.asInstanceOf[AstNodeFor]
    assertEquals(str(inner.cond), "Le(c1, min(4, c0))")
  }

  islTest("a subclass constructor returns its subclass") {
    val user: AstNodeUser = AstNodeUser(AstExpr.fromVal(Val(7)))
    assertEquals(str(user.expr), "7")
    val block: AstNodeBlock = AstNodeBlock(AstNodeList(user))
    assertEquals(block.children.size, 1)
  }

  islTest("callbacks receive objects of their subclass") {
    val kinds = List.newBuilder[String]
    loopNest.foreachDescendantTopDown { node =>
      kinds += node.getClass.getSimpleName
      true
    }
    assertEquals(kinds.result(), List("AstNodeFor", "AstNodeUser"))
  }

  islTest("ISL's alternative names for subclass methods are omitted") {
    // isl_ast_expr_get_id and isl_ast_expr_get_op_arg duplicate AstExprId.id and AstExprOp.arg.
    assert(!typeChecks("(expr: AstExpr) => expr.id"))
    assert(!typeChecks("(expr: AstExpr) => expr.opArg(0)"))
    assert(typeChecks("(expr: AstExprId) => expr.id"))
    assert(typeChecks("(expr: AstExprOp) => expr.arg(0)"))
  }

  islTest("schedule trees have subclasses too") {
    val root = ScheduleNode.fromDomain(UnionSet("{ S[i] : 0 <= i < 4 }"))
    val domainNode = root match
      case node: ScheduleNodeDomain => node
      case other => fail(s"expected a domain node, got ${other.getClass.getSimpleName}")
    assert(domainNode.firstChild.isInstanceOf[ScheduleNodeLeaf])
    // The domain node's own domain and the domain reaching any node are different ISL functions.
    assertEquals(domainNode.getDomain.toString, "{ S[i] : 0 <= i <= 3 }")
    // `domain` holds the statement instances reaching a node: none at the root, all of them below it.
    assertEquals(domainNode.domain.toString, "{  }")
    assertEquals(domainNode.firstChild.domain.toString, "{ S[i] : 0 <= i <= 3 }")
  }
