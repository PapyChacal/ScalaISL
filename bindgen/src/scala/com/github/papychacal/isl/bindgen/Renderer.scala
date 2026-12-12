package com.github.papychacal.isl.bindgen

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.collection.mutable

final case class RenderedFile(name: String, contents: String)

final case class RenderingResult(files: Vector[RenderedFile], diagnostics: Vector[String])

object ScalaRenderer:
  private final case class Callback(name: String, cType: CType)

  def render(model: IslModel): RenderingResult =
    val diagnostics = mutable.ArrayBuffer.empty[String]
    val callbacks = collectCallbacks(model)
    val callbackNames = callbacks.map(callback => callback.cType.canonical -> callback.name).toMap
    val rawFunctions = model.functions.flatMap { function =>
      rawSignature(function, callbackNames) match
        case Right(signature) => Some(function -> signature)
        case Left(reason) =>
          diagnostics += s"unsupported raw declaration ${function.signature}: $reason"
          None
    }
    val functionParts = rawFunctions.grouped(200).zipWithIndex.flatMap { (group, index) =>
      group.map(_._1.name -> index)
    }.toMap

    val unsafe = renderUnsafe(rawFunctions, callbacks, functionParts)
    val api = renderApi(model, rawFunctions.map(_._1), callbackNames, functionParts, diagnostics)
    RenderingResult(
      Vector(RenderedFile("unsafe.scala", unsafe), RenderedFile("api.scala", api)),
      diagnostics.toVector.sorted
    )

  def write(result: RenderingResult, output: Path): Unit =
    Files.createDirectories(output)
    result.files.foreach(file => Files.writeString(output.resolve(file.name), file.contents, StandardCharsets.UTF_8))
    Files.writeString(
      output.resolve("generation-report.txt"),
      if result.diagnostics.isEmpty then "All declarations were mapped.\n"
      else result.diagnostics.mkString("", "\n", "\n"),
      StandardCharsets.UTF_8
    )

  private def collectCallbacks(model: IslModel): Vector[Callback] =
    model.functions.iterator.flatMap(_.parameters.iterator.map(_.cType).filter(_.isCallback))
      .toVector.distinctBy(_.canonical).sortBy(_.canonical).zipWithIndex
      .map((cType, index) => Callback(s"Callback${index + 1}", cType))

  private def renderUnsafe(
      functions: Vector[(FunctionDecl, String)],
      callbacks: Vector[Callback],
      functionParts: Map[String, Int]
  ): String =
    val callbackText = callbacks.map { callback =>
      val result = rawType(callback.cType.callbackResult.get, Map.empty).getOrElse("Unit")
      val params = callback.cType.callbackParameters.zipWithIndex.map { (parameter, index) =>
        s"arg${index + 1}: ${rawType(parameter, Map.empty).getOrElse("Pointer")}" 
      }.mkString(", ")
      s"""trait ${callback.name}:
         |  @Delegate def invoke($params): $result
         |""".stripMargin
    }.mkString("\n")
    val libraries = functions.groupBy((function, _) => functionParts(function.name)).toVector.sortBy(_._1).map { (part, declarations) =>
      val methods = declarations.map { (function, signature) =>
        val docs = documentation(function)
        s"$docs  $signature"
      }.mkString("\n\n")
      s"trait ISLLibrary$part:\n$methods"
    }.mkString("\n\n")
    val instances = functionParts.values.toSet.toVector.sorted.map { part =>
      s"  lazy val part$part: ISLLibrary$part = NativeLibrary.load(classOf[ISLLibrary$part])"
    }.mkString("\n")
    s"""package com.github.papychacal.isl.unsafe
       |
       |import jnr.ffi.Pointer
       |import jnr.ffi.annotations.Delegate
       |
       |$callbackText
       |$libraries
       |
       |object ISLLibrary:
       |$instances
       |""".stripMargin

  private def rawSignature(function: FunctionDecl, callbackNames: Map[String, String]): Either[String, String] =
    for
      result <- rawType(function.result, callbackNames)
      parameters <- sequence(function.parameters.map { parameter =>
        rawType(parameter.cType, callbackNames).map(tpe => s"${scalaIdentifier(parameter.name)}: $tpe")
      })
    yield s"def ${scalaIdentifier(function.name)}(${parameters.mkString(", ")}): $result"

  private def rawType(cType: CType, callbackNames: Map[String, String]): Either[String, String] =
    if cType.isCallback then callbackNames.get(cType.canonical).toRight(s"unregistered callback ${cType.spelling}")
    else if cType.isPointer && cType.pointee.exists(t => normalize(t.canonical) == "char") then Right("String")
    else if cType.isPointer then Right("Pointer")
    else
      normalize(cType.canonical) match
        case "void" => Right("Unit")
        case "_Bool" | "bool" => Right("Boolean")
        case "float" => Right("Float")
        case "double" | "long double" => Right("Double")
        case value if value.startsWith("enum ") => Right("Int")
        case value if integer32(value) => Right("Int")
        case value if integer64(value) => Right("Long")
        case value => Left(s"unsupported by-value C type '$value'")

  /**
   * Object types whose owned wrappers never release their native object.
   *
   * A context can only be freed once every object referencing it is freed, and the
   * JVM cleaner runs in no particular order, so releasing contexts would mostly fail
   * and do so from the cleaner thread while the context may still be in use.
   */
  private val NeverReleased = Set("isl_ctx")

  private def renderApi(
      model: IslModel,
      functions: Vector[FunctionDecl],
      callbackNames: Map[String, String],
      functionParts: Map[String, Int],
      diagnostics: mutable.ArrayBuffer[String]
  ): String =
    val objectTypes = model.objectTypes.toVector.sorted
    val freeFunctions = functions.filter(f => f.name.endsWith("_free") && f.parameters.size == 1)
      .flatMap(f => Model.objectType(f.parameters.head.cType).map(_ -> f)).toMap
    val copyFunctions = functions.filter(f => f.name.endsWith("_copy") && f.parameters.size == 1)
      .flatMap(f => Model.objectType(f.parameters.head.cType).map(_ -> f)).toMap
    val contextGetters = functions.filter { function =>
      Model.objectType(function.result).contains("isl_ctx") && function.parameters.size == 1
    }.flatMap { function =>
      Model.objectType(function.parameters.head.cType).map(_ -> function)
    }.toMap

    val enums = model.enums.filterNot(e => Set("isl_bool", "isl_stat").contains(e.name))
      .filter(_.values.nonEmpty).map(renderEnum).mkString("\n")

    val classes = objectTypes.map { objectType =>
      val className = scalaTypeName(objectType)
      val instanceCandidates = functions.filter(f => f.parameters.headOption.flatMap(p => Model.objectType(p.cType)).contains(objectType))
        .filterNot(f => f.name.endsWith("_free") || f.name.endsWith("_copy"))
      val instanceMethods = renderPublicMethods(instanceCandidates, Some(objectType), hasReceiver = true, model, callbackNames, functionParts, copyFunctions, contextGetters, diagnostics)
      val companionCandidates = functions.filter(f => Model.objectType(f.result).contains(objectType))
        .filterNot(f => f.parameters.headOption.flatMap(p => Model.objectType(p.cType)).contains(objectType))
      val companionMethods = renderPublicMethods(companionCandidates, Some(objectType), hasReceiver = false, model, callbackNames, functionParts, copyFunctions, contextGetters, diagnostics)
      val free = freeFunctions.get(objectType).filterNot(_ => NeverReleased.contains(objectType))
        .map(f => s"pointer => ${nativeLibrary(f.name, functionParts)}.${scalaIdentifier(f.name)}(pointer)")
        .getOrElse("_ => ()")
      val copyMethod = copyFunctions.get(objectType).flatMap { function =>
        contextExpression(objectType, "handle.pointer", contextGetters, functionParts) match
          case Right(context) => Some(
            s"""  /** Return an independently owned native copy. */
               |  def copy: $className = $className.owned(
               |    NativeCall.requiredPointer($context, "${function.name}")(${nativeLibrary(function.name, functionParts)}.${scalaIdentifier(function.name)}(handle.pointer))
               |  )
               |""".stripMargin
          )
          case Left(reason) =>
            diagnostics += s"unsupported Scala copy method ${function.signature}: $reason"
            None
      }.getOrElse("")
      val classBody = copyMethod + instanceMethods
      val classDefinition =
        val declaration = s"final class $className private[isl] (private[isl] val handle: NativeHandle)"
        if classBody.isEmpty then declaration else s"$declaration:\n$classBody"
      val wrappers =
        s"""  private[isl] def owned(pointer: Pointer): $className = new $className(NativeHandle.owned(pointer, $free))
           |  private[isl] def borrowed(pointer: Pointer): $className = new $className(NativeHandle.borrowed(pointer))""".stripMargin
      s"""$classDefinition
         |
         |object $className:
         |$wrappers
         |$companionMethods
         |""".stripMargin
    }.mkString("\n")

    val objectFunctionNames = objectTypes.flatMap { objectType =>
      functions.filter(f => f.parameters.headOption.flatMap(p => Model.objectType(p.cType)).contains(objectType)).map(_.name) ++
        functions.filter(f => Model.objectType(f.result).contains(objectType)).map(_.name)
    }.toSet
    val globals = renderPublicMethods(functions.filterNot(f => objectFunctionNames.contains(f.name)), None, hasReceiver = false, model,
      callbackNames, functionParts, copyFunctions, contextGetters, diagnostics)

    s"""package com.github.papychacal.isl
       |
       |import jnr.ffi.Pointer
       |import com.github.papychacal.isl.{unsafe => native}
       |
       |$enums
       |$classes
       |object ISL:
       |$globals
       |""".stripMargin

  private def renderPublicMethods(
      functions: Vector[FunctionDecl],
      owner: Option[String],
      hasReceiver: Boolean,
      model: IslModel,
      callbackNames: Map[String, String],
      functionParts: Map[String, Int],
      copyFunctions: Map[String, FunctionDecl],
      contextGetters: Map[String, FunctionDecl],
      diagnostics: mutable.ArrayBuffer[String]
  ): String =
    def render(stripGetFrom: FunctionDecl => Boolean) = functions.flatMap { function =>
      renderPublicMethod(function, owner, hasReceiver, model, callbackNames, functionParts, copyFunctions, contextGetters,
        stripGet = stripGetFrom(function)) match
        case Right(method) => Some(method)
        case Left(reason) =>
          diagnostics += s"unsupported Scala API declaration ${function.signature}: $reason"
          None
    }
    val initiallyRendered = render(_ => true)
    val collidingGetters = initiallyRendered.groupBy(_._1).valuesIterator.filter(_.size > 1).flatten
      .map(_._2).filter(isGetFunction(_, owner)).toSet
    collidingGetters.toVector.sorted.foreach { functionName =>
      diagnostics += s"kept get prefix for $functionName because stripping it would create a Scala signature collision"
    }
    val rendered = if collidingGetters.isEmpty then initiallyRendered else render(function => !collidingGetters.contains(function.name))
    // Type erasure can make distinct C signatures collide. Keep one binding and report every collision.
    rendered.groupBy(_._1).toVector.sortBy(_._1).map { (signature, choices) =>
      if choices.size > 1 then
        diagnostics += s"Scala signature collision '$signature': ${choices.map(_._2).mkString(", ")}"
      choices.head._3
    }.mkString

  private def renderPublicMethod(
      function: FunctionDecl,
      owner: Option[String],
      hasReceiver: Boolean,
      model: IslModel,
      callbackNames: Map[String, String],
      functionParts: Map[String, Int],
      copyFunctions: Map[String, FunctionDecl],
      contextGetters: Map[String, FunctionDecl],
      stripGet: Boolean
  ): Either[String, (String, String, String)] =
    if function.result.isCallback then
      return Left("returning a native callback requires an explicit lifetime policy")
    val dropped = if hasReceiver then 1 else 0
    val visibleParameters = function.parameters.drop(dropped)
    for
      resultType <- publicResultType(function, model, callbackNames)
      parameterTypes <- sequence(visibleParameters.map(p => publicType(p.cType, model, callbackNames, isResult = false)))
      context <- callContext(function, hasReceiver, model, contextGetters, functionParts)
      arguments <- sequence(function.parameters.zipWithIndex.map { (parameter, index) =>
        if hasReceiver && index == 0 then
          parameter.ownership match
            case Some(Ownership.Take) =>
              Model.objectType(parameter.cType).flatMap(copyFunctions.get)
                .map(copy => s"${nativeLibrary(copy.name, functionParts)}.${scalaIdentifier(copy.name)}(handle.pointer)")
                .toRight(s"receiver is __isl_take but has no copy function")
            case _ => Right("handle.pointer")
        else renderArgument(function, parameter, scalaIdentifier(parameter.name), model, callbackNames, functionParts, copyFunctions)
      })
      persistent = persistentCallback(function)
      callbackBindings =
        if persistent then function.parameters.zip(arguments).zipWithIndex.collect {
          case ((parameter, expression), index) if parameter.cType.isCallback => (index, s"_callback${index + 1}", expression)
        }
        else Vector.empty
      callArguments = arguments.zipWithIndex.map { (argument, index) =>
        callbackBindings.find(_._1 == index).map(_._2).getOrElse(argument)
      }
      effectiveOwnership = function.resultOwnership.orElse(
        Option.when(function.name.endsWith("_alloc") || function.constructor)(Ownership.Give)
      )
      converted <- renderResult(function, effectiveOwnership,
        s"${nativeLibrary(function.name, functionParts)}.${scalaIdentifier(function.name)}(${callArguments.mkString(", ")})", context, model)
    yield
      val ordinaryMethodName =
        if !hasReceiver && owner.nonEmpty && isCompanionConstructor(function, owner.get) then "apply"
        else publicMethodName(function.name, owner, stripGet)
      val originalMethodName = publicMethodName(function.name, owner, stripGet = false)
      val methodName =
        if hasReceiver && visibleParameters.isEmpty && originalMethodName == "toStr" && resultType == "String" then "toString"
        else ordinaryMethodName
      val renderedParameters = visibleParameters.zip(parameterTypes).map { (parameter, tpe) =>
        parameter -> s"${scalaIdentifier(parameter.name)}: $tpe"
      }
      val regularParameters = renderedParameters.filterNot((parameter, _) => isContext(parameter)).map(_._2)
      val contextParameters = renderedParameters.filter((parameter, _) => isContext(parameter)).map(_._2)
      val regularClause =
        if regularParameters.nonEmpty then s"(${regularParameters.mkString(", ")})"
        else if contextParameters.isEmpty && methodName == "apply" then "()"
        else ""
      val contextClause = Option.when(contextParameters.nonEmpty)(s"(using ${contextParameters.mkString(", ")})").getOrElse("")
      val parameterClauses = regularClause + contextClause
      val finalResultType = if persistent then s"CallbackRegistration[$resultType]" else resultType
      val signature = s"$methodName(${parameterTypes.mkString(",")})"
      val callbackDoc = Option.when(persistent)("The returned registration retains native callback objects while it remains reachable.").toSeq
      val docs = documentation(function, extra = callbackDoc)
      val declaration = if methodName == "toString" then "override def" else "def"
      val method =
        if persistent then
          val bindings = callbackBindings.map((_, variable, expression) => s"    val $variable = $expression").mkString("\n")
          val retained = callbackBindings.map(_._2).mkString("List(", ", ", ")")
          s"$docs  $declaration $methodName$parameterClauses: $finalResultType =\n$bindings\n    CallbackRegistration($converted, $retained)\n"
        else s"$docs  $declaration $methodName$parameterClauses: $finalResultType = $converted\n"
      (signature, function.name, method)

  private def isContext(parameter: Parameter): Boolean =
    Model.objectType(parameter.cType).contains("isl_ctx")

  private def renderArgument(
      function: FunctionDecl,
      parameter: Parameter,
      name: String,
      model: IslModel,
      callbackNames: Map[String, String],
      functionParts: Map[String, Int],
      copyFunctions: Map[String, FunctionDecl]
  ): Either[String, String] =
    Model.objectType(parameter.cType) match
      case Some(objectType) =>
        parameter.ownership match
          case Some(Ownership.Take) => copyFunctions.get(objectType)
            .map(copy => s"${nativeLibrary(copy.name, functionParts)}.${scalaIdentifier(copy.name)}($name.handle.pointer)")
            .toRight(s"${parameter.name} is __isl_take but $objectType has no copy function")
          case _ => Right(s"$name.handle.pointer")
      case None if parameter.cType.isCallback =>
        val callbackName = callbackNames(parameter.cType.canonical)
        val argumentTypes = parameter.cType.callbackParameters.map(t => rawType(t, Map.empty).getOrElse("Pointer"))
        val taken = CallbackOwnershipRules.takenArguments.getOrElse((function.name, parameter.name), Set.empty)
        val ownedBindings = parameter.cType.callbackParameters.zipWithIndex.collect {
          case (cType, index) if taken.contains(index) && Model.objectType(cType).nonEmpty =>
            val variable = s"_ownedArg${index + 1}"
            val objectType = Model.objectType(cType).get
            (index, variable, s"val $variable = ${wrapObject(objectType, "owned", s"arg${index + 1}")}")
        }
        val convertedArguments = parameter.cType.callbackParameters.zipWithIndex.map { (cType, index) =>
          ownedBindings.find(_._1 == index).map(_._2).getOrElse(callbackArgument(cType, s"arg${index + 1}"))
        }.mkString(", ")
        val invocation = s"$name($convertedArguments)"
        val convertedResult = callbackResult(parameter.cType.callbackResult.get, invocation)
        val body =
          if ownedBindings.isEmpty then convertedResult
          else
            val bindings = ownedBindings.map(_._3).mkString("; ")
            s"{ $bindings; $convertedResult }"
        Right(s"new native.$callbackName { def invoke(${argumentTypes.zipWithIndex.map((t, i) => s"arg${i + 1}: $t").mkString(", ")}): ${rawType(parameter.cType.callbackResult.get, Map.empty).getOrElse("Unit")} = $body }")
      case None =>
        publicCTypeName(parameter.cType) match
          case "isl_bool" => Right(s"if $name then 1 else 0")
          case "isl_stat" => Right(s"$name.nativeValue")
          case "isl_size" => Right(name)
          case value if value.startsWith("enum isl_") => Right(s"$name.nativeValue")
          case _ => Right(name)

  private def callbackArgument(cType: CType, name: String): String =
    Model.objectType(cType) match
      case Some(objectType) => wrapObject(objectType, "borrowed", name)
      case None => publicCTypeName(cType) match
        case "isl_bool" => s"IslBool.fromNative($name)"
        case "isl_stat" => s"IslStat.fromNative($name)"
        case "isl_size" => name
        case value if value.startsWith("enum isl_") =>
          s"${scalaTypeName(value.stripPrefix("enum "))}.fromNative($name)"
        case _ => name

  private def callbackResult(cType: CType, invocation: String): String =
    Model.objectType(cType) match
      case Some(_) => s"$invocation.handle.pointer"
      case None => publicCTypeName(cType) match
        case "isl_bool" | "isl_stat" => s"$invocation.nativeValue"
        case "isl_size" => invocation
        case value if value.startsWith("enum isl_") => s"$invocation.nativeValue"
        case _ => invocation

  private def wrapObject(objectType: String, ownership: String, pointer: String): String =
    s"${scalaTypeName(objectType)}.$ownership($pointer)"

  private def renderResult(
      function: FunctionDecl,
      ownership: Option[Ownership],
      call: String,
      context: Option[String],
      model: IslModel
  ): Either[String, String] =
    Model.objectType(function.result) match
      case Some(objectType) =>
        val wrap = if ownership.contains(Ownership.Give) then "owned" else "borrowed"
        if objectType == "isl_ctx" && function.name.startsWith("isl_ctx_alloc") then
          Right(s"Ctx.$wrap(NativeCall.allocateContext(\"${function.name}\")($call))")
        else if objectType == "isl_ctx" && function.name.endsWith("_get_ctx") then
          Right(s"Ctx.$wrap(NativeCall.contextPointer(\"${function.name}\")($call))")
        else context.toRight(s"cannot recover an ISL context for object result").map { ctx =>
          if OptionalObjectResults.names.contains(function.name) then
            s"NativeCall.optionalPointer($ctx, \"${function.name}\")($call).map(${scalaTypeName(objectType)}.$wrap)"
          else
            s"${scalaTypeName(objectType)}.$wrap(NativeCall.requiredPointer($ctx, \"${function.name}\")($call))"
        }
      case None =>
        publicCTypeName(function.result) match
          case "void" => Right(call)
          case "isl_bool" => Right(checkedCall("boolean", function.name, call, context))
          case "isl_stat" => Right(checkedCall("status", function.name, call, context))
          case "isl_size" => Right(checkedCall("size", function.name, call, context))
          case value if value.startsWith("enum isl_") =>
            val enumName = value.stripPrefix("enum ")
            val checked = enumErrorValue(enumName, model)
              .map(error => checkedCall("enumValue", function.name, call, context, Some(error.toString)))
              .getOrElse(call)
            Right(s"${scalaTypeName(enumName)}.fromNative($checked)")
          case _ => Right(call)

  private def checkedCall(
      method: String,
      nativeSymbol: String,
      call: String,
      context: Option[String],
      extraArgument: Option[String] = None
  ): String =
    val arguments = (Seq(s"\"$nativeSymbol\"") ++ extraArgument).mkString(", ")
    context match
      case Some(ctx) => s"NativeCall.$method($ctx, $arguments)($call)"
      case None => s"NativeCall.$method($arguments)($call)"

  private def publicResultType(
      function: FunctionDecl,
      model: IslModel,
      callbackNames: Map[String, String]
  ): Either[String, String] =
    Model.objectType(function.result) match
      case Some(objectType) =>
        val name = scalaTypeName(objectType)
        Right(if OptionalObjectResults.names.contains(function.name) then s"Option[$name]" else name)
      case None => publicType(function.result, model, callbackNames, isResult = true)

  private def callContext(
      function: FunctionDecl,
      hasReceiver: Boolean,
      model: IslModel,
      contextGetters: Map[String, FunctionDecl],
      functionParts: Map[String, Int]
  ): Either[String, Option[String]] =
    if function.name.startsWith("isl_ctx_alloc") ||
        (Model.objectType(function.result).contains("isl_ctx") && function.name.endsWith("_get_ctx")) then Right(None)
    else if Model.objectType(function.result).isEmpty && !checkedScalarResult(function.result, model) then Right(None)
    else if hasReceiver then
      Model.objectType(function.parameters.head.cType)
        .toRight("receiver has no object type")
        .flatMap(objectType => contextExpression(objectType, "handle.pointer", contextGetters, functionParts).map(Some(_)))
    else
      function.parameters.collectFirst {
        case parameter if Model.objectType(parameter.cType).nonEmpty => parameter
      } match
        case Some(parameter) =>
          val objectType = Model.objectType(parameter.cType).get
          contextExpression(objectType, s"${scalaIdentifier(parameter.name)}.handle.pointer", contextGetters, functionParts).map(Some(_))
        case None =>
          if Model.objectType(function.result).nonEmpty then Left("object result has no context-bearing argument")
          else Right(None)

  private def contextExpression(
      objectType: String,
      pointer: String,
      contextGetters: Map[String, FunctionDecl],
      functionParts: Map[String, Int]
  ): Either[String, String] =
    if objectType == "isl_ctx" then Right(pointer)
    else contextGetters.get(objectType)
      .toRight(s"$objectType has no context getter")
      .map(getter => s"${nativeLibrary(getter.name, functionParts)}.${scalaIdentifier(getter.name)}($pointer)")

  private def publicType(
      cType: CType,
      model: IslModel,
      callbackNames: Map[String, String],
      isResult: Boolean,
      callbackBoundary: Boolean = false
  ): Either[String, String] =
    Model.objectType(cType) match
      case Some(objectType) => Right(scalaTypeName(objectType))
      case None if cType.isCallback =>
        for
          result <- publicType(cType.callbackResult.get, model, callbackNames, isResult = true, callbackBoundary = true)
          parameters <- sequence(cType.callbackParameters.map(publicType(_, model, callbackNames, isResult = false, callbackBoundary = true)))
        yield s"(${parameters.mkString(", ")}) => $result"
      case None if cType.isPointer && cType.pointee.exists(t => normalize(t.canonical) == "char") => Right("String")
      case None if cType.isPointer => Right("Pointer")
      case None =>
        publicCTypeName(cType) match
          case "void" => Right("Unit")
          case "isl_bool" => Right(if callbackBoundary then "IslBool" else "Boolean")
          case "isl_stat" => Right(if callbackBoundary || !isResult then "IslStat" else "Unit")
          case "isl_size" => Right("Int")
          case value if value.startsWith("enum isl_") =>
            val enumName = scalaTypeName(value.stripPrefix("enum "))
            Right(enumName)
          case "_Bool" | "bool" => Right("Boolean")
          case "float" => Right("Float")
          case "double" | "long double" => Right("Double")
          case value if integer32(value) => Right("Int")
          case value if integer64(value) => Right("Long")
          case value => Left(s"unsupported Scala type '$value'")

  private def renderEnum(enumDecl: EnumDecl): String =
    val typeName = scalaTypeName(enumDecl.name)
    val unique = enumDecl.values.distinctBy(_.name).filterNot(isErrorEnumValue)
    val cases = unique.map { value =>
      val prefix = enumDecl.name + "_"
      val short = value.name.stripPrefix(prefix)
      s"  case ${enumCaseName(short)} extends $typeName(${value.value})"
    }.mkString("\n")
    val lookups = unique.distinctBy(_.value).map { value =>
      val prefix = enumDecl.name + "_"
      s"    case ${value.value} => ${enumCaseName(value.name.stripPrefix(prefix))}"
    }.mkString("\n")
    s"""enum $typeName(val nativeValue: Int):
       |$cases
       |
       |object $typeName:
       |  private[isl] def fromNative(value: Int): $typeName = value match
       |$lookups
       |    case other => throw IllegalArgumentException(s"invalid $typeName ABI value: $$other")
       |""".stripMargin

  private def checkedScalarResult(cType: CType, model: IslModel): Boolean =
    publicCTypeName(cType) match
      case "isl_bool" | "isl_stat" | "isl_size" => true
      case value if value.startsWith("enum isl_") => enumErrorValue(value.stripPrefix("enum "), model).nonEmpty
      case _ => false

  private def enumErrorValue(enumName: String, model: IslModel): Option[Long] =
    model.enums.find(_.name == enumName).flatMap(_.values.find(isErrorEnumValue)).map(_.value)

  private def isErrorEnumValue(value: EnumValue): Boolean =
    value.value == -1 && value.name.toLowerCase.endsWith("_error")

  private def publicCTypeName(cType: CType): String =
    val spelling = normalize(cType.spelling)
    if Set("isl_bool", "isl_stat", "isl_size").contains(spelling) then spelling
    else normalize(cType.canonical)

  private def documentation(function: FunctionDecl, extra: Seq[String] = Seq.empty): String =
    ScaladocFormatter.format(
      function.comment.toSeq ++ extra ++ Seq(s"Native symbol: `${function.name}`."),
      "  "
    )

  private def persistentCallback(function: FunctionDecl): Boolean =
    function.parameters.exists(_.cType.isCallback) &&
      (function.name.startsWith("isl_ast_build_set_") ||
        function.name == "isl_access_info_set_restrict" ||
        function.name == "isl_access_info_alloc")

  private def nativeLibrary(functionName: String, functionParts: Map[String, Int]): String =
    s"native.ISLLibrary.part${functionParts(functionName)}"

  private object CallbackOwnershipRules:
    // libclang's function-pointer type erases annotations on nested parameters.
    // Keep these source-reviewed exceptions explicit until the model reads tokens for nested declarators.
    val takenArguments: Map[(String, String), Set[Int]] = Map(
      ("isl_set_foreach_point", "fn") -> Set(0),
      ("isl_union_set_foreach_point", "fn") -> Set(0)
    )

  private object OptionalObjectResults:
    // These functions explicitly use a null result to represent absence as well
    // as failure. NativeCall distinguishes the two using the freshly reset ctx.
    val names: Set[String] = Set(
      "isl_ast_node_get_annotation",
      "isl_ast_node_if_get_else",
      "isl_ast_node_if_get_else_node"
    )

  private def publicMethodName(cName: String, receiver: Option[String], stripGet: Boolean): String =
    val prefix = receiver.map(_ + "_").getOrElse("isl_")
    lowerCamel(cName.stripPrefix(prefix)) match
      case name if stripGet && name.startsWith("get") && name.drop(3).headOption.exists(_.isUpper) =>
        scalaIdentifier(name.drop(3).updated(0, name.charAt(3).toLower))
      case name => scalaIdentifier(name)

  private def isGetFunction(functionName: String, receiver: Option[String]): Boolean =
    val prefix = receiver.map(_ + "_").getOrElse("isl_")
    val name = lowerCamel(functionName.stripPrefix(prefix))
    name.startsWith("get") && name.drop(3).headOption.exists(_.isUpper)

  private def isCompanionConstructor(function: FunctionDecl, owner: String): Boolean =
    function.constructor || function.name == s"${owner}_alloc" || function.name == s"${owner}_read_from_str"

  private def scalaTypeName(cName: String): String =
    cName.stripPrefix("enum ").stripPrefix("isl_").split('_').filter(_.nonEmpty)
      .map(part => part.head.toUpper + part.tail).mkString match
        case "Bool" => "IslBool"
        case "Stat" => "IslStat"
        case other => other

  private def enumCaseName(name: String): String =
    val candidate = name.split('_').filter(_.nonEmpty).map(part => part.head.toUpper + part.tail.toLowerCase).mkString
    if candidate.headOption.exists(_.isDigit) then s"Value$candidate" else candidate

  private def lowerCamel(value: String): String =
    val parts = value.split('_').filter(_.nonEmpty)
    if parts.isEmpty then "apply" else parts.head + parts.drop(1).map(p => p.head.toUpper + p.tail).mkString

  private val reserved = Set("type", "val", "var", "def", "object", "class", "trait", "enum", "given", "using", "match", "case", "then", "else", "if", "for", "while", "do", "try", "catch", "finally", "throw", "return", "new", "this", "super", "extends", "with", "export", "import", "package", "private", "protected", "override", "abstract", "final", "sealed", "implicit", "inline", "opaque", "end", "derives")
  private def scalaIdentifier(value: String): String =
    if reserved.contains(value) || value.headOption.exists(_.isDigit) then s"`$value`" else value

  private def normalize(value: String): String =
    value.replace("const ", "").replace("volatile ", "").replace("restrict ", "").trim

  private def integer32(value: String): Boolean =
    Set("char", "signed char", "unsigned char", "short", "short int", "unsigned short", "unsigned short int",
      "int", "signed int", "unsigned int", "int32_t", "uint32_t", "isl_bool", "isl_stat", "isl_size").contains(value)

  private def integer64(value: String): Boolean =
    Set("long", "long int", "unsigned long", "unsigned long int", "long long", "long long int",
      "unsigned long long", "unsigned long long int", "int64_t", "uint64_t", "size_t", "ssize_t").contains(value)

  private def sequence[A](values: Vector[Either[String, A]]): Either[String, Vector[A]] =
    values.foldLeft[Either[String, Vector[A]]](Right(Vector.empty)) { (acc, value) =>
      for existing <- acc; next <- value yield existing :+ next
    }
