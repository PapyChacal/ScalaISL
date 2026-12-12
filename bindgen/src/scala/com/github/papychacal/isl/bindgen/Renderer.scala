package com.github.papychacal.isl.bindgen

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.collection.mutable

final case class RenderedFile(name: String, contents: String)

final case class RenderingResult(files: Vector[RenderedFile], diagnostics: Vector[String])

object ScalaRenderer:
  /**
   * A raw native function: Scala types shared by both platforms.
   *
   * Types are `Ptr`, `String` (a C string), `Int`, `Long`, `Float`, `Double`,
   * `Boolean` and, for results only, `Unit`. A callback is passed as the `Ptr`
   * of its trampoline.
   */
  private final case class RawFunction(function: FunctionDecl, result: String, parameters: Vector[(String, String)]):
    def name: String = function.name
    def takesResultString: Boolean = result == "String" && function.resultOwnership.contains(Ownership.Give)

  /**
   * One native callback signature, served by one trampoline per platform.
   *
   * The last C parameter is ISL's `void *user`, which carries the registry key of
   * the Scala function; that function receives the other parameters.
   */
  private final case class Shape(index: Int, result: String, parameters: Vector[String]):
    def stub: String = s"shape$index"
    def method: String = s"invoke$index"
    def scalaParameters: Vector[String] = parameters.init
    def closureType: String = s"(${scalaParameters.mkString(", ")}) => $result"

  /** Generated file locations, relative to the generator's output directory. */
  object Layout:
    val shared = "shared"
    val jvm = "jvm"
    val native = "native"
    val jvmResources = "jvm-resources"
    val metadata = s"$jvmResources/META-INF/native-image/io.github.papychacal/scalaisl/reachability-metadata.json"

  def render(model: IslModel): RenderingResult =
    val diagnostics = mutable.ArrayBuffer.empty[String]
    val shapes = collectShapes(model)
    val rawFunctions = model.functions.flatMap { function =>
      rawFunction(function) match
        case Right(raw) => Some(raw)
        case Left(reason) =>
          diagnostics += s"unsupported raw declaration ${function.signature}: $reason"
          None
    }
    val functionParts = rawFunctions.grouped(200).zipWithIndex.flatMap { (group, index) =>
      group.map(_.name -> index)
    }.toMap

    val api = renderApi(model, rawFunctions.map(_.function), shapes, functionParts, diagnostics)
    RenderingResult(
      Vector(
        RenderedFile(s"${Layout.shared}/api.scala", api),
        RenderedFile(s"${Layout.jvm}/unsafe.scala", renderJvmUnsafe(rawFunctions, shapes.values.toVector.distinct, functionParts)),
        RenderedFile(s"${Layout.native}/unsafe.scala", renderNativeUnsafe(rawFunctions, shapes.values.toVector.distinct, functionParts)),
        RenderedFile(Layout.metadata, renderNativeImageMetadata(rawFunctions, shapes.values.toVector.distinct))
      ),
      diagnostics.toVector.sorted
    )

  def write(result: RenderingResult, output: Path): Unit =
    Files.createDirectories(output)
    result.files.foreach { file =>
      val path = output.resolve(file.name)
      Files.createDirectories(path.getParent)
      Files.writeString(path, file.contents, StandardCharsets.UTF_8)
    }
    Files.writeString(
      output.resolve("generation-report.txt"),
      if result.diagnostics.isEmpty then "All declarations were mapped.\n"
      else result.diagnostics.mkString("", "\n", "\n"),
      StandardCharsets.UTF_8
    )

  /** Callback types, by canonical spelling, that a trampoline can serve. */
  private def collectShapes(model: IslModel): scala.collection.immutable.Map[String, Shape] =
    val callbackTypes = model.functions.iterator.flatMap(_.parameters.iterator.map(_.cType).filter(_.isCallback))
      .toVector.distinctBy(_.canonical)
    val signatures = callbackTypes.flatMap(cType => callbackSignature(cType).toOption.map(cType.canonical -> _))
    val indices = signatures.map(_._2).distinct.sortBy(_.toString).zipWithIndex.toMap
    signatures.map { (canonical, signature) =>
      canonical -> Shape(indices(signature) + 1, signature._1, signature._2)
    }.toMap

  private def callbackSignature(cType: CType): Either[String, (String, Vector[String])] =
    for
      result <- rawType(cType.callbackResult.get)
      parameters <- sequence(cType.callbackParameters.map(rawType))
      _ <- Either.cond(parameters.lastOption.contains("Ptr") && cType.callbackParameters.lastOption.exists(isVoidPointer),
        (), s"callback ${cType.spelling} does not end with a void *user parameter")
      _ <- Either.cond(!(result +: parameters).contains("String"), (), s"callback ${cType.spelling} passes a C string")
      _ <- Either.cond(trampolineErrorValue(result, jvm = true).nonEmpty, (), s"callback ${cType.spelling} has no error value")
    yield (result, parameters)

  private def isVoidPointer(cType: CType): Boolean =
    !cType.isCallback && cType.pointee.exists(t => normalize(t.canonical) == "void")

  /** The value a trampoline returns to ISL when the Scala function threw. */
  private def trampolineErrorValue(result: String, jvm: Boolean): Option[String] = result match
    case "Int" => Some("-1")
    case "Long" => Some("-1L")
    case "Ptr" => Some(if jvm then "MemorySegment.NULL" else "null")
    case "Unit" => Some("()")
    case _ => None

  private def rawFunction(function: FunctionDecl): Either[String, RawFunction] =
    for
      result <- rawType(function.result)
      parameters <- sequence(function.parameters.map { parameter =>
        rawType(parameter.cType).map(scalaIdentifier(parameter.name) -> _)
      })
    yield RawFunction(function, result, parameters)

  private def rawType(cType: CType): Either[String, String] =
    if cType.isCallback then Right("Ptr")
    else if cType.isPointer && cType.pointee.exists(t => normalize(t.canonical) == "char") then Right("String")
    else if cType.isPointer then Right("Ptr")
    else
      normalize(cType.canonical) match
        case "void" => Right("Unit")
        case "_Bool" | "bool" => Right("Boolean")
        case "float" => Right("Float")
        case "double" => Right("Double")
        case value if narrowInteger(value) => Left(s"unsupported narrow by-value C type '$value'")
        case value if value.startsWith("enum ") => Right("Int")
        case value if integer32(value) => Right("Int")
        case value if integer64(value) => Right("Long")
        case value => Left(s"unsupported by-value C type '$value'")

  /** Raw files differ per platform; their Scala signatures do not. */
  private def rawParameters(raw: RawFunction): String =
    raw.parameters.map((name, tpe) => s"$name: $tpe").mkString(", ")

  private def rawParts(functions: Vector[RawFunction], functionParts: Map[String, Int]): Vector[(Int, Vector[RawFunction])] =
    functions.groupBy(raw => functionParts(raw.name)).toVector.sortBy(_._1)

  private def jvmLayout(raw: String): String = raw match
    case "Ptr" | "String" => "ADDRESS"
    case "Int" => "JAVA_INT"
    case "Long" => "JAVA_LONG"
    case "Float" => "JAVA_FLOAT"
    case "Double" => "JAVA_DOUBLE"
    case "Boolean" => "JAVA_BOOLEAN"

  private def jvmDescriptor(result: String, parameters: Vector[String]): String =
    if result == "Unit" then s"FunctionDescriptor.ofVoid(${parameters.map(jvmLayout).mkString(", ")})"
    else s"FunctionDescriptor.of(${(result +: parameters).map(jvmLayout).mkString(", ")})"

  private def jvmCarrier(raw: String): String = raw match
    case "Ptr" | "String" => "MemorySegment"
    case other => other

  /** FFM downcalls: each function links its `MethodHandle` on first use. */
  private def renderJvmUnsafe(
      functions: Vector[RawFunction],
      shapes: Vector[Shape],
      functionParts: Map[String, Int]
  ): String =
    val trampolines = shapes.sortBy(_.index).map { shape =>
      val parameters = shape.parameters.zipWithIndex.map((tpe, i) => s"arg${i + 1}: ${jvmCarrier(tpe)}")
      val arguments = shape.scalaParameters.indices.map(i => s"arg${i + 1}").mkString(", ")
      val user = s"arg${shape.parameters.size}"
      val invocation = s"Callbacks.lookup[${shape.closureType}]($user)($arguments)"
      val body = if shape.result == "Ptr" then s"NativeLibrary.address($invocation)" else invocation
      s"""  def ${shape.method}(${parameters.mkString(", ")}): ${jvmCarrier(shape.result)} =
         |    Callbacks.guard(${trampolineErrorValue(shape.result, jvm = true).get})($body)
         |  lazy val ${shape.stub}: Ptr =
         |    NativeLibrary.upcall(this, "${shape.method}", ${jvmDescriptor(shape.result, shape.parameters)})
         |""".stripMargin
    }.mkString
    val libraries = rawParts(functions, functionParts).map { (part, declarations) =>
      val methods = declarations.zipWithIndex.map { (raw, index) =>
        val handle = s"handle$index"
        val arguments = raw.parameters.map { (name, tpe) =>
          tpe match
            case "Ptr" => s"NativeLibrary.address($name)"
            case "String" => s"NativeLibrary.cString(__arena, $name)"
            case _ => name
        }.mkString(", ")
        val invocation = s"__h.invokeExact($arguments)"
        val call = raw.result match
          case "Unit" => s"($invocation: Unit)"
          case "Ptr" => s"$invocation.asInstanceOf[MemorySegment]"
          case "String" =>
            val decode = if raw.takesResultString then "takeString" else "string"
            s"NativeLibrary.$decode($invocation.asInstanceOf[MemorySegment])"
          case tpe => s"$invocation.asInstanceOf[$tpe]"
        val body =
          if raw.parameters.exists(_._2 == "String") then
            s"""    val __arena = Arena.ofConfined()
               |    try $call
               |    finally __arena.close()""".stripMargin
          else s"    $call"
        s"""  private var $handle: MethodHandle = null
           |${documentation(raw.function)}  def ${scalaIdentifier(raw.name)}(${rawParameters(raw)}): ${raw.result} =
           |    var __h = $handle
           |    if __h == null then
           |      __h = NativeLibrary.downcall("${raw.name}", ${jvmDescriptor(raw.result, raw.parameters.map(_._2))})
           |      $handle = __h
           |$body
           |""".stripMargin
      }.mkString("\n")
      s"object ISLLibrary$part:\n$methods"
    }.mkString("\n")
    s"""package com.github.papychacal.isl.unsafe
       |
       |import java.lang.foreign.{Arena, FunctionDescriptor, MemorySegment}
       |import java.lang.foreign.ValueLayout.*
       |import java.lang.invoke.MethodHandle
       |import com.github.papychacal.isl.Callbacks
       |
       |/** One upcall per native callback signature; see `Callbacks`. */
       |object Trampolines:
       |$trampolines
       |$libraries
       |""".stripMargin

  private def nativeCarrier(raw: String): String = raw match
    case "String" => "CString"
    case other => other

  /**
   * Scala Native externs, wrapped so that strings convert the same way as on the JVM.
   *
   * No `@link`: ISL is compiled from the sources shipped in the jar, so `-lisl` is never needed.
   */
  private def renderNativeUnsafe(
      functions: Vector[RawFunction],
      shapes: Vector[Shape],
      functionParts: Map[String, Int]
  ): String =
    val trampolines = shapes.sortBy(_.index).map { shape =>
      val parameters = shape.parameters.zipWithIndex.map((tpe, i) => s"arg${i + 1}: $tpe")
      val arguments = shape.scalaParameters.indices.map(i => s"arg${i + 1}").mkString(", ")
      val user = s"arg${shape.parameters.size}"
      val types = (shape.parameters :+ shape.result).mkString(", ")
      s"""  val ${shape.stub}: Ptr = CFuncPtr.toPtr(
         |    CFuncPtr${shape.parameters.size}.fromScalaFunction[$types] { (${parameters.mkString(", ")}) =>
         |      Callbacks.guard(${trampolineErrorValue(shape.result, jvm = false).get})(Callbacks.lookup[${shape.closureType}]($user)($arguments))
         |    }
         |  ).asInstanceOf[Ptr]
         |""".stripMargin
    }.mkString
    val functionPointers = shapes.map(_.parameters.size).distinct.sorted.map(n => s"CFuncPtr$n").mkString(", ")
    val libraries = rawParts(functions, functionParts).map { (part, declarations) =>
      val externs = declarations.map { raw =>
        val parameters = raw.parameters.map((name, tpe) => s"$name: ${nativeCarrier(tpe)}").mkString(", ")
        s"  def ${scalaIdentifier(raw.name)}($parameters): ${nativeCarrier(raw.result)} = extern"
      }.mkString("\n")
      val methods = declarations.map { raw =>
        val arguments = raw.parameters.map { (name, tpe) =>
          if tpe == "String" then s"NativeLibrary.cString($name)(using __zone)" else name
        }.mkString(", ")
        val invocation = s"ISLExtern$part.${scalaIdentifier(raw.name)}($arguments)"
        val call = raw.result match
          case "String" => s"NativeLibrary.${if raw.takesResultString then "takeString" else "string"}($invocation)"
          case _ => invocation
        val body =
          if raw.parameters.exists(_._2 == "String") then s"Zone.acquire { (__zone: Zone) => $call }"
          else call
        s"${documentation(raw.function)}  def ${scalaIdentifier(raw.name)}(${rawParameters(raw)}): ${raw.result} =\n    $body\n"
      }.mkString("\n")
      s"""@extern
         |private[unsafe] object ISLExtern$part:
         |$externs
         |
         |object ISLLibrary$part:
         |$methods""".stripMargin
    }.mkString("\n")
    s"""package com.github.papychacal.isl.unsafe
       |
       |import scala.scalanative.unsafe.{extern, CFuncPtr, $functionPointers, CString, Zone}
       |import com.github.papychacal.isl.Callbacks
       |
       |/** One C function pointer per native callback signature; see `Callbacks`. */
       |object Trampolines:
       |$trampolines
       |$libraries
       |""".stripMargin

  private def metadataType(raw: String): String = raw match
    case "Unit" => "void"
    case "Ptr" | "String" => "void*"
    case "Int" => "jint"
    case "Long" => "jlong"
    case "Float" => "jfloat"
    case "Double" => "jdouble"
    case "Boolean" => "jboolean"

  private def jvmClassName(raw: String): String = raw match
    case "Ptr" | "String" => "java.lang.foreign.MemorySegment"
    case other => other.toLowerCase

  private def jsonStrings(values: Seq[String]): String = values.map(v => s"\"$v\"").mkString("[", ", ", "]")

  /**
   * GraalVM Native Image metadata shipped in the JVM jar.
   *
   * Native Image compiles FFM call stubs ahead of time, so it must know every
   * downcall and upcall signature. It must also keep the bundled library resource
   * and the trampoline methods targeted by upcalls.
   */
  private def renderNativeImageMetadata(functions: Vector[RawFunction], shapes: Vector[Shape]): String =
    val trampolineClass = "com.github.papychacal.isl.unsafe.Trampolines$"
    val free = ("Unit", Vector("Ptr"))
    val downcalls = (functions.map(raw => (raw.result, raw.parameters.map(_._2))) :+ free)
      .map((result, parameters) => (metadataType(result), parameters.map(metadataType)))
      .distinct.sortBy(_.toString)
      .map((result, parameters) =>
        s"""      { "returnType": "$result", "parameterTypes": ${jsonStrings(parameters)} }""")
    val sortedShapes = shapes.sortBy(_.index)
    // Plain upcall signatures: GraalVM 25.0 ignores the newer "directUpcalls" form.
    val upcalls = sortedShapes.map(shape => (metadataType(shape.result), shape.parameters.map(metadataType))).distinct
      .map((result, parameters) =>
        s"""      { "returnType": "$result", "parameterTypes": ${jsonStrings(parameters)} }""")
    val methods = sortedShapes.map { shape =>
      s"""        { "name": "${shape.method}", "parameterTypes": ${jsonStrings(shape.parameters.map(jvmClassName))} }"""
    }
    s"""{
       |  "resources": [
       |    { "glob": "native/*" }
       |  ],
       |  "reflection": [
       |    {
       |      "type": "$trampolineClass",
       |      "methods": [
       |${methods.mkString(",\n")}
       |      ]
       |    }
       |  ],
       |  "foreign": {
       |    "downcalls": [
       |${downcalls.mkString(",\n")}
       |    ],
       |    "upcalls": [
       |${upcalls.mkString(",\n")}
       |    ]
       |  }
       |}
       |""".stripMargin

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
      shapes: Map[String, Shape],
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
      val instanceMethods = renderPublicMethods(instanceCandidates, Some(objectType), hasReceiver = true, model, shapes, functionParts, copyFunctions, contextGetters, diagnostics)
      val companionCandidates = functions.filter(f => Model.objectType(f.result).contains(objectType))
        .filterNot(f => f.parameters.headOption.flatMap(p => Model.objectType(p.cType)).contains(objectType))
      val companionMethods = renderPublicMethods(companionCandidates, Some(objectType), hasReceiver = false, model, shapes, functionParts, copyFunctions, contextGetters, diagnostics)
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
        s"""  private[isl] def owned(pointer: Ptr): $className = new $className(NativeHandle.owned(pointer, $free))
           |  private[isl] def borrowed(pointer: Ptr): $className = new $className(NativeHandle.borrowed(pointer))""".stripMargin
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
      shapes, functionParts, copyFunctions, contextGetters, diagnostics)

    s"""package com.github.papychacal.isl
       |
       |import com.github.papychacal.isl.{unsafe => native}
       |import com.github.papychacal.isl.unsafe.Ptr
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
      shapes: Map[String, Shape],
      functionParts: Map[String, Int],
      copyFunctions: Map[String, FunctionDecl],
      contextGetters: Map[String, FunctionDecl],
      diagnostics: mutable.ArrayBuffer[String]
  ): String =
    def render(stripGetFrom: FunctionDecl => Boolean) = functions.flatMap { function =>
      renderPublicMethod(function, owner, hasReceiver, model, shapes, functionParts, copyFunctions, contextGetters,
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
      shapes: Map[String, Shape],
      functionParts: Map[String, Int],
      copyFunctions: Map[String, FunctionDecl],
      contextGetters: Map[String, FunctionDecl],
      stripGet: Boolean
  ): Either[String, (String, String, String)] =
    if function.result.isCallback then
      return Left("returning a native callback requires an explicit lifetime policy")
    val dropped = if hasReceiver then 1 else 0
    val persistent = persistentCallback(function)
    def userVariable(index: Int) = if persistent then s"_callback${index + 1}" else s"_user${index + 1}"
    for
      users <- callbackUsers(function)
      userIndices = users.map(_._2).toSet
      visibleParameters = function.parameters.zipWithIndex.drop(dropped)
        .filterNot((_, index) => userIndices.contains(index)).map(_._1)
      resultType <- publicResultType(function, model, shapes)
      parameterTypes <- sequence(visibleParameters.map(p => publicType(p.cType, model, shapes, isResult = false)))
      context <- callContext(function, hasReceiver, model, contextGetters, functionParts)
      arguments <- sequence(function.parameters.zipWithIndex.map { (parameter, index) =>
        if hasReceiver && index == 0 then
          parameter.ownership match
            case Some(Ownership.Take) =>
              Model.objectType(parameter.cType).flatMap(copyFunctions.get)
                .map(copy => s"${nativeLibrary(copy.name, functionParts)}.${scalaIdentifier(copy.name)}(handle.pointer)")
                .toRight(s"receiver is __isl_take but has no copy function")
            case _ => Right("handle.pointer")
        else if userIndices.contains(index) then
          Right(if persistent then s"${userVariable(index)}.user" else userVariable(index))
        else if parameter.cType.isCallback then Right(s"native.Trampolines.${shapes(parameter.cType.canonical).stub}")
        else renderArgument(parameter, scalaIdentifier(parameter.name), functionParts, copyFunctions)
      })
      closures = users.map { (callback, user) =>
        val parameter = function.parameters(callback)
        (userVariable(user), renderClosure(function, parameter, scalaIdentifier(parameter.name), shapes, functionParts, copyFunctions))
      }
      effectiveOwnership = function.resultOwnership.orElse(
        Option.when(function.name.endsWith("_alloc") || function.constructor)(Ownership.Give)
      )
      converted <- renderResult(function, effectiveOwnership,
        s"${nativeLibrary(function.name, functionParts)}.${scalaIdentifier(function.name)}(${arguments.mkString(", ")})", context, model)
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
      val callbackDoc = Option.when(persistent)("The returned registration keeps the callbacks registered while it remains reachable.").toSeq
      val docs = documentation(function, extra = callbackDoc)
      val declaration = if methodName == "toString" then "override def" else "def"
      val method =
        if persistent then
          val bindings = closures.map((variable, closure) => s"    val $variable = Callbacks.persistent($closure)").mkString("\n")
          val retained = closures.map(_._1).mkString("List(", ", ", ")")
          s"$docs  $declaration $methodName$parameterClauses: $finalResultType =\n$bindings\n    CallbackRegistration($converted, $retained)\n"
        else
          val body = closures.foldRight(converted) { case ((variable, closure), inner) =>
            s"Callbacks.scoped($closure) { $variable => $inner }"
          }
          s"$docs  $declaration $methodName$parameterClauses: $finalResultType = $body\n"
      (signature, function.name, method)

  private def isContext(parameter: Parameter): Boolean =
    Model.objectType(parameter.cType).contains("isl_ctx")

  /**
   * Pair every callback parameter with the `void *user` parameter that follows it.
   *
   * The user pointer carries the callback's registry key, so the Scala API hides it.
   */
  private def callbackUsers(function: FunctionDecl): Either[String, Vector[(Int, Int)]] =
    sequence(function.parameters.zipWithIndex.collect {
      case (parameter, index) if parameter.cType.isCallback =>
        callbackSignature(parameter.cType).flatMap { _ =>
          function.parameters.lift(index + 1).filter(next => isVoidPointer(next.cType))
            .map(_ => index -> (index + 1))
            .toRight(s"callback ${parameter.name} is not followed by its void *user argument")
        }
    })

  /** A Scala function over raw arguments, registered for the callback's trampoline. */
  private def renderClosure(
      function: FunctionDecl,
      parameter: Parameter,
      name: String,
      shapes: Map[String, Shape],
      functionParts: Map[String, Int],
      copyFunctions: Map[String, FunctionDecl]
  ): String =
    val shape = shapes(parameter.cType.canonical)
    val visible = parameter.cType.callbackParameters.dropRight(1)
    val resultType = Model.objectType(parameter.cType.callbackResult.get)
    // An object returned by an ISL callback is always __isl_give: ISL keeps the reference
    // it receives, so hand it a copy while the Scala wrapper keeps its own.
    val resultCopy = resultType.flatMap(copyFunctions.get)
    // Every ISL callback returning a copyable object whose first argument has the same type
    // takes that argument (map, map_descendant, at_each_domain): the wrapper must own it.
    val takenByConvention =
      if resultCopy.nonEmpty && visible.headOption.flatMap(Model.objectType) == resultType then Set(0) else Set.empty[Int]
    val taken = CallbackOwnershipRules.takenArguments.getOrElse((function.name, parameter.name), Set.empty) ++ takenByConvention
    val ownedBindings = visible.zipWithIndex.collect {
      case (cType, index) if taken.contains(index) && Model.objectType(cType).nonEmpty =>
        val variable = s"_ownedArg${index + 1}"
        val objectType = Model.objectType(cType).get
        (index, variable, s"val $variable = ${wrapObject(objectType, "owned", s"arg${index + 1}")}")
    }
    val convertedArguments = visible.zipWithIndex.map { (cType, index) =>
      ownedBindings.find(_._1 == index).map(_._2).getOrElse(callbackArgument(cType, s"arg${index + 1}"))
    }.mkString(", ")
    val invocation = s"$name($convertedArguments)"
    val convertedResult = resultCopy match
      case Some(copy) => s"${nativeLibrary(copy.name, functionParts)}.${scalaIdentifier(copy.name)}($invocation.handle.pointer)"
      case None => callbackResult(parameter.cType.callbackResult.get, invocation)
    val body =
      if ownedBindings.isEmpty then convertedResult
      else s"{ ${ownedBindings.map(_._3).mkString("; ")}; $convertedResult }"
    val parameters = shape.scalaParameters.zipWithIndex.map((tpe, index) => s"arg${index + 1}: $tpe").mkString(", ")
    s"($parameters) => $body"

  private def renderArgument(
      parameter: Parameter,
      name: String,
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
      shapes: Map[String, Shape]
  ): Either[String, String] =
    Model.objectType(function.result) match
      case Some(objectType) =>
        val name = scalaTypeName(objectType)
        Right(if OptionalObjectResults.names.contains(function.name) then s"Option[$name]" else name)
      case None => publicType(function.result, model, shapes, isResult = true)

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
      shapes: Map[String, Shape],
      isResult: Boolean,
      callbackBoundary: Boolean = false
  ): Either[String, String] =
    Model.objectType(cType) match
      case Some(objectType) => Right(scalaTypeName(objectType))
      case None if cType.isCallback =>
        for
          result <- publicType(cType.callbackResult.get, model, shapes, isResult = true, callbackBoundary = true)
          // The trailing void *user parameter carries the registry key; Scala closures need none.
          parameters <- sequence(cType.callbackParameters.dropRight(1)
            .map(publicType(_, model, shapes, isResult = false, callbackBoundary = true)))
        yield s"(${parameters.mkString(", ")}) => $result"
      case None if cType.isPointer && cType.pointee.exists(t => normalize(t.canonical) == "char") => Right("String")
      case None if cType.isPointer => Right("Ptr")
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
    s"native.ISLLibrary${functionParts(functionName)}"

  private object CallbackOwnershipRules:
    // libclang's function-pointer type erases annotations on nested parameters.
    // Keep these source-reviewed exceptions explicit until the model reads tokens for nested declarators.
    val takenArguments: Map[(String, String), Set[Int]] = Map(
      ("isl_set_foreach_point", "fn") -> Set(0),
      ("isl_union_set_foreach_point", "fn") -> Set(0),
      ("isl_ast_build_set_create_leaf", "fn") -> Set(0)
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

  /** C integers narrower than `int`, which FFM and Scala Native would need to widen explicitly. */
  private def narrowInteger(value: String): Boolean =
    Set("char", "signed char", "unsigned char", "short", "short int", "unsigned short", "unsigned short int").contains(value)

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
