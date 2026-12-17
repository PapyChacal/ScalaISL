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

    // Windows x64 uses LLP64. Only C long narrows, not size_t or long long.
    lazy val narrowLong: RawFunction =
      def carrier(t: CType, raw: String): String = normalize(t.spelling) match
        case "long" | "long int" | "unsigned long" | "unsigned long int" => "Int"
        case _ => raw
      copy(result = carrier(function.result, result), parameters =
        parameters.zip(function.parameters).map { case ((name, tpe), p) => name -> carrier(p.cType, tpe) })

    def widenResult(call: String): String =
      if result == narrowLong.result then call
      else if function.result.spelling.startsWith("unsigned") then s"Integer.toUnsignedLong($call)"
      else s"{ val result: Int = $call; result.toLong }"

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
        RenderedFile(Layout.metadata, renderNativeImageMetadata(rawFunctions, shapes.values.toVector.distinct,
          userData = UserDataFunctions.find(rawFunctions.map(_.function)).nonEmpty))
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
    case "CLong" => "NativeLibrary.cLong"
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
        val narrow = raw.narrowLong
        def layoutType(tpe: String, small: String) = if tpe == small then tpe else "CLong"
        val layout = jvmDescriptor(layoutType(raw.result, narrow.result),
          raw.parameters.zip(narrow.parameters).map((p, n) => layoutType(p._2, n._2)))
        def invoke(abi: RawFunction): String =
          val arguments = abi.parameters.zip(raw.parameters).map { case ((name, tpe), (_, original)) =>
            tpe match
              case "Ptr" => s"NativeLibrary.address($name)"
              case "String" => s"NativeLibrary.cString(__arena, $name)"
              case _ if tpe != original => s"$name.toInt"
              case _ => name
          }.mkString(", ")
          val invocation = s"__h.invokeExact($arguments)"
          abi.result match
            case "Unit" => s"($invocation: Unit)"
            case "Ptr" => s"$invocation.asInstanceOf[MemorySegment]"
            case "String" =>
              val decode = if raw.takesResultString then "takeString" else "string"
              s"NativeLibrary.$decode($invocation.asInstanceOf[MemorySegment])"
            case tpe => s"$invocation.asInstanceOf[$tpe]"
        val dispatch = if narrow == raw then invoke(raw) else
          s"if NativeLibrary.cLong.byteSize() == 4 then ${raw.widenResult(invoke(narrow))} else ${invoke(raw)}"
        val body =
          if raw.parameters.exists(_._2 == "String") then
            s"""    val __arena = Arena.ofConfined()
               |    try $dispatch
               |    finally __arena.close()""".stripMargin
          else s"    $dispatch"
        s"""  private var $handle: MethodHandle = null
           |${documentation(raw.function)}  def ${scalaIdentifier(raw.name)}(${rawParameters(raw)}): ${raw.result} =
           |    var __h = $handle
           |    if __h == null then
           |      __h = NativeLibrary.downcall("${raw.name}", $layout)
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
      def externsFor(group: Vector[RawFunction]) = group.map { raw =>
        val parameters = raw.parameters.map((name, tpe) => s"$name: ${nativeCarrier(tpe)}").mkString(", ")
        s"  def ${scalaIdentifier(raw.name)}($parameters): ${nativeCarrier(raw.result)} = extern"
      }.mkString("\n")
      val externs = externsFor(declarations)
      val windows = declarations.filter(raw => raw.narrowLong != raw).map(_.narrowLong)
      val windowsExterns = if windows.isEmpty then "" else
        s"@extern\nprivate[unsafe] object ISLWindows$part:\n${externsFor(windows)}\n"
      val methods = declarations.map { raw =>
        val arguments = raw.parameters.map { (name, tpe) =>
          if tpe == "String" then s"NativeLibrary.cString($name)(using __zone)" else name
        }.mkString(", ")
        val invocation = s"ISLExtern$part.${scalaIdentifier(raw.name)}($arguments)"
        val call = raw.result match
          case "String" => s"NativeLibrary.${if raw.takesResultString then "takeString" else "string"}($invocation)"
          case _ if raw.narrowLong != raw =>
            val args = raw.narrowLong.parameters.zip(raw.parameters).map { case ((name, tpe), (_, original)) =>
              if tpe == original then name else s"$name.toInt"
            }.mkString(", ")
            val win = raw.widenResult(s"ISLWindows$part.${scalaIdentifier(raw.name)}($args)")
            s"if scala.scalanative.meta.LinktimeInfo.isWindows then $win else $invocation"
          case _ => invocation
        val body =
          if raw.parameters.exists(_._2 == "String") then s"Zone.acquire { (__zone: Zone) => $call }"
          else call
        s"${documentation(raw.function)}  def ${scalaIdentifier(raw.name)}(${rawParameters(raw)}): ${raw.result} =\n    $body\n"
      }.mkString("\n")
      s"""@extern
         |private[unsafe] object ISLExtern$part:
         |$externs
         |$windowsExterns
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
  private def renderNativeImageMetadata(functions: Vector[RawFunction], shapes: Vector[Shape], userData: Boolean): String =
    val trampolineClass = "com.github.papychacal.isl.unsafe.Trampolines$"
    // The free function of identifiers carrying a Scala value: `void (*)(void *)`, hand-written in `UserDataRelease`.
    val userDataUpcall = Option.when(userData)(("Unit", Vector("Ptr")))
    val userDataReflection = Option.when(userData)(
      s"""    {
         |      "type": "com.github.papychacal.isl.unsafe.UserDataRelease$$",
         |      "methods": [
         |        { "name": "release", "parameterTypes": ${jsonStrings(Seq(jvmClassName("Ptr")))} }
         |      ]
         |    }""".stripMargin)
    val free = ("Unit", Vector("Ptr"))
    val downcalls = (functions.flatMap(raw => Vector(raw, raw.narrowLong)).map(raw => (raw.result, raw.parameters.map(_._2))) :+ free)
      .map((result, parameters) => (metadataType(result), parameters.map(metadataType)))
      .distinct.sortBy(_.toString)
      .map((result, parameters) =>
        s"""      { "returnType": "$result", "parameterTypes": ${jsonStrings(parameters)} }""")
    val sortedShapes = shapes.sortBy(_.index)
    // Plain upcall signatures: GraalVM 25.0 ignores the newer "directUpcalls" form.
    val upcalls = (sortedShapes.map(shape => (shape.result, shape.parameters)) ++ userDataUpcall)
      .map((result, parameters) => (metadataType(result), parameters.map(metadataType))).distinct
      .map((result, parameters) =>
        s"""      { "returnType": "$result", "parameterTypes": ${jsonStrings(parameters)} }""")
    val methods = sortedShapes.map { shape =>
      s"""        { "name": "${shape.method}", "parameterTypes": ${jsonStrings(shape.parameters.map(jvmClassName))} }"""
    }
    s"""{
       |  "resources": [
       |    { "glob": "native/*/*" }
       |  ],
       |  "reflection": [
       |    {
       |      "type": "$trampolineClass",
       |      "methods": [
       |${methods.mkString(",\n")}
       |      ]
       |    }${userDataReflection.fold("")(",\n" + _)}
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
      allFunctions: Vector[FunctionDecl],
      shapes: Map[String, Shape],
      functionParts: Map[String, Int],
      diagnostics: mutable.ArrayBuffer[String]
  ): String =
    val userData = UserDataFunctions.find(allFunctions)
    val functions = allFunctions.filterNot(f => userData.exists(_.replaced.contains(f.name)))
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

    diagnostics ++= callbackOwnershipDiagnostics(functions, copyFunctions)
    val lists = listTypes(objectTypes, functions, copyFunctions, freeFunctions, contextGetters)

    val enums = model.enums.filterNot(e => Set("isl_bool", "isl_stat").contains(e.name))
      .filter(_.values.nonEmpty).map(renderEnum(_, diagnostics)).mkString("\n")

    val (conversionsTo, conversions) = renderConversions(model, objectTypes, functions, functionParts, copyFunctions, contextGetters, diagnostics)
    val hierarchy = Hierarchy(model.subclassFamilies.filter(f => objectTypes.contains(f.root)), functions, model.aliases)
    def receiverType(function: FunctionDecl) = function.parameters.headOption.flatMap(p => Model.objectType(p.cType))
    // Classes are listed root first, so a subclass sees every method its superclasses define.
    val classNames = objectTypes.flatMap(objectType => objectType +: hierarchy.descendants(objectType))
    def omitSuperseded(root: String, function: FunctionDecl): Boolean =
      val replacement = hierarchy.supersededBy(root, function)
      replacement.foreach { by =>
        diagnostics += s"omitted ${function.name}: ISL's manual calls it an alternative name for ${by.name}, " +
          s"which belongs to ${scalaTypeName(hierarchy.owningClass(root, by))}"
      }
      replacement.nonEmpty
    val inheritedSignatures = mutable.Map.empty[String, Set[String]]
    val methodsByClass = classNames.map { cls =>
      val root = hierarchy.rootOf(cls)
      def owned(function: FunctionDecl) = hierarchy.owningClass(root, function) == cls
      val instanceCandidates = functions.filter(f => receiverType(f).contains(root) && owned(f))
        .filterNot(f => f.name.endsWith("_free") || f.name.endsWith("_copy"))
        .filterNot(omitSuperseded(root, _))
        .filterNot(f => lists.contains(cls) && ListType.ReplacedBySeq.exists(suffix => f.name == s"${cls}_$suffix"))
      val inherited = hierarchy.parentOf.get(cls).fold(Set.empty[String])(inheritedSignatures)
      val listNames = lists.get(cls).fold(Map.empty[String, String])(list => Map(list.size.name -> "length"))
      val instanceMethods = renderPublicMethodList(instanceCandidates, Some(cls), hasReceiver = true, model, shapes, functionParts,
        copyFunctions, contextGetters, diagnostics, inherited = inherited, methodNames = hierarchy.methodNames ++ listNames)
        .map(method => if lists.contains(cls) && ListType.Overrides.contains(method.signature) then method.copy(code =
          method.code.replace(s"  def ${method.name}", s"  override def ${method.name}")) else method)
      inheritedSignatures(cls) = inherited ++ instanceMethods.map(_.signature)
      val companionCandidates = functions.filter(f => Model.objectType(f.result).contains(root) && !receiverType(f).contains(root) && owned(f))
        .filterNot(omitSuperseded(root, _))
      val companionMethods = renderPublicMethodList(companionCandidates, Some(cls), hasReceiver = false, model, shapes, functionParts,
        copyFunctions, contextGetters, diagnostics, resultClass = Option.when(cls != root)(cls))
      // Every narrower type gets an exact constructor. Through conversions alone, `PwMultiAff(aff)` would be
      // ambiguous: an affine expression converts to both `MultiAff` and `PwAff`, and neither converts to the other.
      val exactConversions = objectTypes.filter(t => conversions.contains(t -> cls)).map(scalaTypeName)
        .filterNot(from => companionMethods.exists(_.signature == s"apply($from)"))
        .map { from =>
          s"""  /** Convert a [[$from]]. */
             |  def apply(value: $from): ${scalaTypeName(cls)} = summon[Conversion[$from, ${scalaTypeName(cls)}]](value)
             |""".stripMargin
        }
      val listFactories = lists.get(cls).map(renderListFactories(cls, _, functionParts, contextGetters)).getOrElse("")
      val userDataConstructor = userData.filter(_.owner == cls).map(_.renderConstructor(functionParts)).getOrElse("")
      cls -> (instanceMethods, companionMethods.map(_.code).mkString + exactConversions.mkString + listFactories + userDataConstructor)
    }.toMap

    // A subtype offers every method of its supertypes, as ISL's C++ bindings do: `point.union(unionSet)` converts the
    // point to a union set first. Its own methods take precedence. Among supertypes offering the same signature, the
    // nearest wins, then the one declared first in `struct __isl_subclass(a) __isl_subclass(b)`: ISL's C++ rule.
    val forwarders = classNames.map { cls =>
      val className = scalaTypeName(cls)
      val taken = mutable.Set.from(methodsByClass(cls)._1.map(_.erasedSignature))
      val methods = for
        (ancestor, _) <- model.supertypePaths(cls) if conversions.contains(cls -> ancestor)
        method <- methodsByClass(ancestor)._1 if method.name != "toString" && taken.add(method.erasedSignature)
      yield
        val ancestorName = scalaTypeName(ancestor)
        val arguments =
          (if method.regularParameters.nonEmpty || method.name == "apply" then method.regularParameters.map(_._1).mkString("(", ", ", ")") else "") +
            (if method.contextParameters.nonEmpty then method.contextParameters.map(_._1).mkString("(using ", ", ", ")") else "")
        val docs = documentation(method.function, extra = Seq(s"Converts this value to a [[$ancestorName]] first."))
        s"$docs  def ${method.name}${method.parameterClauses}: ${method.resultType} = summon[Conversion[$className, $ancestorName]](this).${method.name}$arguments\n"
      cls -> methods.mkString
    }.toMap

    val classes = classNames.map { cls =>
      val root = hierarchy.rootOf(cls)
      val className = scalaTypeName(cls)
      val (ownMethods, companionMethods) = methodsByClass(cls)
      val instanceMethods = ownMethods.map(_.code).mkString + forwarders(cls)
      val free = freeFunctions.get(root).filterNot(_ => NeverReleased.contains(root))
        .map(f => s"pointer => ${nativeLibrary(f.name, functionParts)}.${scalaIdentifier(f.name)}(pointer)")
        .getOrElse("_ => ()")
      val copyMethod = copyFunctions.get(cls).flatMap { function =>
        contextExpression(cls, "handle.pointer", contextGetters, functionParts) match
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
      val listMembers = lists.get(cls).map(list => renderListMembers(ownMethods, list)).getOrElse("")
      val userDataGetter = userData.filter(_.owner == cls).map(_.renderGetter(functionParts)).getOrElse("")
      val classBody = copyMethod + instanceMethods + listMembers + userDataGetter + Patterns.members.getOrElse(cls, "")
      val classDefinition =
        // `into`: wherever a value of this class is expected, its subtypes (or, for a list, Scala collections)
        // convert to it without a feature warning.
        val convertible = if model.typesWithSubtypes.contains(cls) || lists.contains(cls) then "into " else ""
        val kind = convertible + (if hierarchy.isBase(cls) then "sealed abstract class" else "final class")
        val sequence = lists.get(cls).fold("")(list => s" extends IndexedSeq[${scalaTypeName(list.element)}]")
        val declaration = hierarchy.parentOf.get(cls) match
          case None => s"$kind $className private[isl] (private[isl] val handle: NativeHandle)$sequence"
          case Some(parent) =>
            s"/** The [[${scalaTypeName(root)}]] subclass for `$cls`. */\n" +
              s"$kind $className private[isl] (nativeHandle: NativeHandle) extends ${scalaTypeName(parent)}(nativeHandle)"
        if classBody.isEmpty then declaration else s"$declaration:\n$classBody"
      // The subclass of a wrapped object is read from ISL once, when the wrapper is made.
      val dispatch = hierarchy.familyByBase.get(cls).map { family =>
        val discriminator = family.discriminator
        val cases = family.subclasses.map { (subclass, value) =>
          val target =
            if hierarchy.isBase(subclass) then s"${scalaTypeName(subclass)}.subclass(pointer, handle)"
            else s"new ${scalaTypeName(subclass)}(handle)"
          s"      case $value => $target"
        }.mkString("\n")
        s"""  private[isl] def subclass(pointer: Ptr, handle: NativeHandle): $className =
           |    ${nativeLibrary(discriminator.name, functionParts)}.${scalaIdentifier(discriminator.name)}(pointer) match
           |$cases
           |      case other => throw IllegalStateException(s"${discriminator.name} returned $$other")
           |""".stripMargin
      }
      val wrappers =
        if cls != root then
          val rootName = scalaTypeName(root)
          s"""  private[isl] def owned(pointer: Ptr): $className = narrow($rootName.owned(pointer))
             |  private[isl] def borrowed(pointer: Ptr): $className = narrow($rootName.borrowed(pointer))
             |  private def narrow(value: $rootName): $className = value match
             |    case value: $className => value
             |    case other => throw IllegalStateException(s"expected $className, ISL returned $${other.getClass.getSimpleName}")""".stripMargin
        else if dispatch.nonEmpty then
          s"""  private[isl] def owned(pointer: Ptr): $className = subclass(pointer, NativeHandle.owned(pointer, $free))
             |  private[isl] def borrowed(pointer: Ptr): $className = subclass(pointer, NativeHandle.borrowed(pointer))""".stripMargin
        else
          s"""  private[isl] def owned(pointer: Ptr): $className = new $className(NativeHandle.owned(pointer, $free))
             |  private[isl] def borrowed(pointer: Ptr): $className = new $className(NativeHandle.borrowed(pointer))""".stripMargin
      s"""$classDefinition
         |
         |object $className:
         |$wrappers
         |${dispatch.getOrElse("")}${conversionsTo.getOrElse(cls, "")}${Patterns.extractors(cls, hierarchy)}$companionMethods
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
       |import scala.Conversion.into
       |import com.github.papychacal.isl.{unsafe => native}
       |import com.github.papychacal.isl.unsafe.Ptr
       |
       |$enums
       |$classes
       |object ISL:
       |$globals
       |""".stripMargin

  /**
   * An ISL list type: an `isl_*_list` with the functions of ISL's list template that the Scala class needs,
   * an indexed getter, a size, an allocator and an `add` that takes the list. Its class is an `IndexedSeq`
   * of its elements. A list type lacking one of them stays an ordinary class.
   */
  private final case class ListType(
      element: String,
      size: FunctionDecl,
      getAt: FunctionDecl,
      alloc: FunctionDecl,
      add: FunctionDecl,
      copyElement: FunctionDecl,
      free: FunctionDecl
  )

  private object ListType:
    /** ISL list functions dropped for the `IndexedSeq` methods doing the same: `foreach`, `map`, `forall`. */
    val ReplacedBySeq: Vector[String] = Vector("foreach", "map", "every")
    /** ISL list methods with the signature of an `IndexedSeq` method, which they override. */
    val Overrides: Set[String] = Set("reverse()")

  private def listTypes(
      objectTypes: Vector[String],
      functions: Vector[FunctionDecl],
      copyFunctions: Map[String, FunctionDecl],
      freeFunctions: Map[String, FunctionDecl],
      contextGetters: Map[String, FunctionDecl]
  ): Map[String, ListType] =
    val byName = functions.map(f => f.name -> f).toMap
    def objectAt(function: FunctionDecl, index: Int) = function.parameters.lift(index).flatMap(p => Model.objectType(p.cType))
    def isInt(cType: CType) = cType.canonical == "int"
    objectTypes.filter(_.endsWith("_list")).flatMap { cls =>
      for
        getAt <- byName.get(s"${cls}_get_at")
        if getAt.parameters.size == 2 && objectAt(getAt, 0).contains(cls) && isInt(getAt.parameters(1).cType)
        element <- Model.objectType(getAt.result)
        size <- byName.get(s"${cls}_size")
        if size.parameters.size == 1 && objectAt(size, 0).contains(cls) && isInt(size.result)
        alloc <- byName.get(s"${cls}_alloc")
        if alloc.parameters.size == 2 && objectAt(alloc, 0).contains("isl_ctx") && Model.objectType(alloc.result).contains(cls)
        add <- byName.get(s"${cls}_add")
        if add.parameters.size == 2 && objectAt(add, 0).contains(cls) && objectAt(add, 1).contains(element) &&
          add.parameters.forall(_.ownership.contains(Ownership.Take)) && Model.objectType(add.result).contains(cls)
        copyElement <- copyFunctions.get(element)
        free <- freeFunctions.get(cls)
        if contextGetters.contains(element)
      yield cls -> ListType(element, size, getAt, alloc, add, copyElement, free)
    }.toMap

  /**
   * The functions behind an identifier's user pointer. ISL's C++ bindings store a `std::any` there and free it
   * through `isl_id_set_free_user`; the Scala API stores any Scala value the same way, through `UserData`.
   * The four functions are replaced: the first two expose the raw pointer, the last two a function pointer.
   */
  private final case class UserDataFunctions(alloc: FunctionDecl, getUser: FunctionDecl, setFreeUser: FunctionDecl,
      getFreeUser: FunctionDecl):
    val owner = "isl_id"
    def replaced: Set[String] = Set(alloc.name, getUser.name, setFreeUser.name, getFreeUser.name)
    private def native(function: FunctionDecl, functionParts: Map[String, Int]) =
      s"${nativeLibrary(function.name, functionParts)}.${scalaIdentifier(function.name)}"

    def renderGetter(functionParts: Map[String, Int]): String =
      s"""  /**
         |   * The Scala value attached by `Id(name, user)`. Identifiers parsed from text or made by ISL carry none,
         |   * and neither do those whose user pointer was set by C code.
         |   */
         |  def user: Option[Any] =
         |    UserData.get(${native(getFreeUser, functionParts)}(handle.pointer), ${native(getUser, functionParts)}(handle.pointer))
         |""".stripMargin

    def renderConstructor(functionParts: Map[String, Int]): String =
      s"""  /**
         |   * An identifier named `name` carrying the Scala value `user`, read back by `user`.
         |   *
         |   * ISL keeps the value until it frees the identifier. Native symbols: `${alloc.name}`, `${setFreeUser.name}`.
         |   */
         |  def apply(name: String, user: Any)(using ctx: Ctx): Id = Id.owned(UserData.attach(user,
         |    key => NativeCall.requiredPointer(ctx.handle.pointer, "${alloc.name}")(${native(alloc, functionParts)}(ctx.handle.pointer, name, key)),
         |    (id, free) => NativeCall.requiredPointer(ctx.handle.pointer, "${setFreeUser.name}")(${native(setFreeUser, functionParts)}(id, free))))
         |""".stripMargin

  private object UserDataFunctions:
    def find(functions: Vector[FunctionDecl]): Option[UserDataFunctions] =
      val byName = functions.map(f => f.name -> f).toMap
      for
        alloc <- byName.get("isl_id_alloc")
        getUser <- byName.get("isl_id_get_user")
        setFreeUser <- byName.get("isl_id_set_free_user")
        getFreeUser <- byName.get("isl_id_get_free_user")
      yield UserDataFunctions(alloc, getUser, setFreeUser, getFreeUser)

  /** `apply(index)`, which `IndexedSeq` requires, and identity equality, which `Seq` would replace. */
  private def renderListMembers(ownMethods: Vector[RenderedMethod], list: ListType): String =
    val element = scalaTypeName(list.element)
    val getter = ownMethods.find(_.functionName == list.getAt.name).map(_.name)
      .getOrElse(throw IllegalStateException(s"${list.getAt.name} has no Scala method"))
    s"""  /** The element at `index`, from 0 to `length - 1`. */
       |  def apply(index: Int): $element =
       |    if index < 0 || index >= length then throw IndexOutOfBoundsException(s"index $$index out of bounds for length $$length")
       |    $getter(index)
       |  /** Reference equality, as for every ISL object: `Seq` would compare elements instead. */
       |  override def equals(that: Any): Boolean = that match
       |    case reference: AnyRef => this eq reference
       |    case _ => false
       |  override def hashCode: Int = System.identityHashCode(this)
       |""".stripMargin

  /** `from`, `apply` and the conversion from Scala collections. */
  private def renderListFactories(
      cls: String,
      list: ListType,
      functionParts: Map[String, Int],
      contextGetters: Map[String, FunctionDecl]
  ): String =
    val className = scalaTypeName(cls)
    val element = scalaTypeName(list.element)
    def native(function: FunctionDecl) = s"${nativeLibrary(function.name, functionParts)}.${scalaIdentifier(function.name)}"
    val elementContext = contextExpression(list.element, "value.handle.pointer", contextGetters, functionParts)
      .getOrElse(throw IllegalStateException(s"${list.element} has no context getter"))
    s"""  /**
       |   * A list of `values`, each converted to a [[$element]].
       |   *
       |   * The list takes the context of its first element; an empty one takes the given context. Built in linear time.
       |   */
       |  def from[A](values: IterableOnce[A])(using context: Ctx, element: ListElement[A, $element]): $className =
       |    $className.owned(NativeList.build[A, $element](values, element, context.handle.pointer,
       |      value => $elementContext,
       |      (context, capacity) => NativeCall.requiredPointer(context, "${list.alloc.name}")(${native(list.alloc)}(context, capacity)),
       |      (context, list, value) => NativeCall.requiredPointer(context, "${list.add.name}")(${native(list.add)}(list, ${native(list.copyElement)}(value.handle.pointer))),
       |      pointer => ${native(list.free)}(pointer)))
       |  /** A list of `values`: same as [[from]]. */
       |  def apply[A](values: IterableOnce[A])(using Ctx, ListElement[A, $element]): $className = from(values)
       |  /** A Scala collection converts to a [[$className]] wherever one is expected; its elements convert to [[$element]]. */
       |  given [A](using Ctx, ListElement[A, $element]): Conversion[IterableOnce[A], $className] = from(_)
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
    renderPublicMethodList(functions, owner, hasReceiver, model, shapes, functionParts, copyFunctions, contextGetters, diagnostics)
      .map(_.code).mkString

  /**
   * The methods of one class or companion, as (Scala signature, C function, code).
   *
   * `inherited` holds the signatures of the superclasses' methods. A method that would override one of them
   * keeps its `get` prefix, or is omitted: the two are different C functions, so neither may replace the other.
   */
  private def renderPublicMethodList(
      functions: Vector[FunctionDecl],
      owner: Option[String],
      hasReceiver: Boolean,
      model: IslModel,
      shapes: Map[String, Shape],
      functionParts: Map[String, Int],
      copyFunctions: Map[String, FunctionDecl],
      contextGetters: Map[String, FunctionDecl],
      diagnostics: mutable.ArrayBuffer[String],
      inherited: Set[String] = Set.empty,
      methodNames: Map[String, String] = Map.empty,
      resultClass: Option[String] = None
  ): Vector[RenderedMethod] =
    def render(stripGetFrom: FunctionDecl => Boolean) = functions.flatMap { function =>
      renderPublicMethod(function, owner, hasReceiver, model, shapes, functionParts, copyFunctions, contextGetters,
        stripGet = stripGetFrom(function), methodNames = methodNames, resultClass = resultClass) match
        case Right(method) => Some(method)
        case Left(reason) =>
          diagnostics += s"unsupported Scala API declaration ${function.signature}: $reason"
          None
    }
    val initiallyRendered = render(_ => true)
    val collidingGetters = initiallyRendered.groupBy(_.signature).valuesIterator.filter(_.size > 1).flatten
      .map(_.functionName).filter(isGetFunction(_, owner)).toSet
    collidingGetters.toVector.sorted.foreach { functionName =>
      diagnostics += s"kept get prefix for $functionName because stripping it would create a Scala signature collision"
    }
    val overridingGetters = initiallyRendered.filter(method => inherited.contains(method.signature))
      .map(_.functionName).filter(isGetFunction(_, owner)).toSet -- collidingGetters
    overridingGetters.toVector.sorted.foreach { functionName =>
      diagnostics += s"kept get prefix for $functionName because its superclass has a method of the same Scala signature"
    }
    val keepGet = collidingGetters ++ overridingGetters
    val rendered = if keepGet.isEmpty then initiallyRendered else render(function => !keepGet.contains(function.name))
    val (overriding, own) = rendered.partition(method => inherited.contains(method.signature))
    overriding.foreach { method =>
      diagnostics += s"omitted ${method.functionName}: its superclass has a method of the same Scala signature '${method.signature}'"
    }
    // Type erasure can make distinct C signatures collide. Keep one binding and report every collision.
    own.groupBy(_.signature).toVector.sortBy(_._1).map { (signature, choices) =>
      if choices.size > 1 then
        diagnostics += s"Scala signature collision '$signature': ${choices.map(_.functionName).mkString(", ")}"
      choices.head
    }

  private def renderPublicMethod(
      function: FunctionDecl,
      owner: Option[String],
      hasReceiver: Boolean,
      model: IslModel,
      shapes: Map[String, Shape],
      functionParts: Map[String, Int],
      copyFunctions: Map[String, FunctionDecl],
      contextGetters: Map[String, FunctionDecl],
      stripGet: Boolean,
      methodNames: Map[String, String] = Map.empty,
      resultClass: Option[String] = None
  ): Either[String, RenderedMethod] =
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
      resultType <- publicResultType(function, model, shapes, resultClass)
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
        s"${nativeLibrary(function.name, functionParts)}.${scalaIdentifier(function.name)}(${arguments.mkString(", ")})", context, model,
        resultClass)
    yield
      val ordinaryMethodName =
        if !hasReceiver && owner.nonEmpty && isCompanionConstructor(function, owner.get) then "apply"
        else methodNames.getOrElse(function.name, publicMethodName(function.name, owner, stripGet))
      val originalMethodName = publicMethodName(function.name, owner, stripGet = false)
      val methodName =
        if hasReceiver && visibleParameters.isEmpty && originalMethodName == "toStr" && resultType == "String" then "toString"
        else ordinaryMethodName
      val renderedParameters = visibleParameters.zip(parameterTypes).map { (parameter, tpe) =>
        parameter -> (scalaIdentifier(parameter.name) -> tpe)
      }
      val regularTyped = renderedParameters.filterNot((parameter, _) => isContext(parameter)).map(_._2)
      val contextTyped = renderedParameters.filter((parameter, _) => isContext(parameter)).map(_._2)
      val regularParameters = regularTyped.map((name, tpe) => s"$name: $tpe")
      val contextParameters = contextTyped.map((name, tpe) => s"$name: $tpe")
      // `apply` always has an explicit parameter list: `AstBuild()` must compile, and a using-only
      // `apply` would leave callers writing `AstBuild.apply`.
      val regularClause =
        if regularParameters.nonEmpty then s"(${regularParameters.mkString(", ")})"
        else if methodName == "apply" then "()"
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
      RenderedMethod(signature, function, method, methodName, regularTyped, contextTyped, parameterClauses, finalResultType)

  /**
   * A public method: `signature` is its name with its Scala parameter types, the key for collisions;
   * `parameters` are (name, Scala type) pairs, the context parameters apart.
   */
  private final case class RenderedMethod(
      signature: String,
      function: FunctionDecl,
      code: String,
      name: String,
      regularParameters: Vector[(String, String)],
      contextParameters: Vector[(String, String)],
      parameterClauses: String,
      resultType: String
  ):
    def functionName: String = function.name

    /** The signature after type erasure: two methods sharing one cannot both be declared in a class. */
    def erasedSignature: String =
      def erase(tpe: String) =
        if tpe.contains("=>") then
          val parameters = tpe.drop(1).takeWhile(_ != ')')
          s"Function${if parameters.isBlank then 0 else parameters.count(_ == ',') + 1}"
        else tpe.takeWhile(_ != '[')
      s"$name(${(regularParameters ++ contextParameters).map((_, tpe) => erase(tpe)).mkString(",")})"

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
    // Every object argument becomes an owned wrapper, which the closure may keep: a taken argument is ISL's
    // reference handed over, a kept one gets a reference of its own. See `callbackArgumentOwnership`.
    val ownedBindings = visible.zipWithIndex.flatMap { (cType, index) =>
      val argument = s"arg${index + 1}"
      val variable = s"_ownedArg${index + 1}"
      callbackArgumentOwnership(parameter, index, copyFunctions).collect {
        case CallbackArgument.Taken(objectType) => (index, variable, s"val $variable = ${wrapObject(objectType, "owned", argument)}")
        case CallbackArgument.Copied(objectType, copy) =>
          (index, variable, s"val $variable = ${wrapObject(objectType, "owned", s"${nativeLibrary(copy.name, functionParts)}.${scalaIdentifier(copy.name)}($argument)")}")
      }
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
          case "isl_size" => Right(name)
          case value if value.startsWith("enum isl_") => Right(s"$name.nativeValue")
          case _ => Right(name)

  private def callbackArgument(cType: CType, name: String): String =
    Model.objectType(cType) match
      case Some(objectType) => wrapObject(objectType, "borrowed", name)
      case None => publicCTypeName(cType) match
        case "isl_bool" => s"($name == 1)"
        case "isl_size" => name
        case value if value.startsWith("enum isl_") =>
          s"${scalaTypeName(value.stripPrefix("enum "))}.fromNative($name)"
        case _ => name

  private def callbackResult(cType: CType, invocation: String): String =
    Model.objectType(cType) match
      case Some(_) => s"$invocation.handle.pointer"
      case None => publicCTypeName(cType) match
        // A failure is a Scala exception, which the trampoline turns into ISL's error value.
        case "isl_bool" => s"(if $invocation then 1 else 0)"
        case "isl_stat" => s"{ $invocation; 0 }"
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
      model: IslModel,
      resultClass: Option[String] = None
  ): Either[String, String] =
    Model.objectType(function.result).map(objectType => resultClass.getOrElse(objectType)) match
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
      shapes: Map[String, Shape],
      resultClass: Option[String] = None
  ): Either[String, String] =
    Model.objectType(function.result).map(objectType => resultClass.getOrElse(objectType)) match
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
          case "isl_bool" => Right("Boolean")
          case "isl_stat" if isResult => Right("Unit")
          case "isl_stat" => Left("an isl_stat argument has no Scala counterpart")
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

  private def renderEnum(enumDecl: EnumDecl, diagnostics: mutable.ArrayBuffer[String]): String =
    val typeName = scalaTypeName(enumDecl.name)
    val unique = enumDecl.values.distinctBy(_.name).filterNot(isErrorEnumValue)
    val prefix = enumValuePrefix(enumDecl)
    unique.filterNot(_.name.startsWith(prefix)).foreach { value =>
      diagnostics += s"enum value ${value.name} does not start with $prefix; its Scala case keeps the full name"
    }
    def caseName(value: EnumValue) = enumCaseName(value.name.stripPrefix(prefix))
    // The first value declared with a given number is the Scala case; later ones are aliases of it.
    val canonical = unique.distinctBy(_.value)
    val canonicalByValue = canonical.map(value => value.value -> value).toMap
    val aliases = unique.filterNot(canonical.contains)
    val cases = canonical.map { value =>
      s"  case ${caseName(value)} extends $typeName(${value.value})"
    }.mkString("\n")
    val aliasDefinitions = aliases.map { value =>
      val target = canonicalByValue(value.value)
      s"""  /** Alias of [[${caseName(target)}]]: `${value.name}` and `${target.name}` have the same value. */
         |  val ${caseName(value)}: ${caseName(target)}.type = ${caseName(target)}
         |""".stripMargin
    }.mkString("\n")
    val lookups = canonical.map { value =>
      s"    case ${value.value} => ${caseName(value)}"
    }.mkString("\n")
    s"""enum $typeName(val nativeValue: Int):
       |$cases
       |
       |object $typeName:
       |${aliasDefinitions}${if aliases.isEmpty then "" else "\n"}  private[isl] def fromNative(value: Int): $typeName = value match
       |$lookups
       |    case other => throw IllegalArgumentException(s"invalid $typeName ABI value: $$other")
       |""".stripMargin

  /** ISL names enum values after the enum, without its `_type` suffix: `isl_dim_type` has `isl_dim_set`. */
  private def enumValuePrefix(enumDecl: EnumDecl): String =
    enumDecl.name.stripSuffix("_type") + "_"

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

  /**
   * Conversions between object types, by target type, from `struct __isl_subclass(super) isl_type`.
   *
   * Each direct pair converts through ISL's own function, `isl_union_set_from_set` or `isl_set_to_union_set`.
   * The companion of every supertype offers a `given Conversion` from each of its subtypes, direct or not:
   * a point converts to a union set through a basic set and a set.
   * Returns the definitions by companion, and the (subtype, supertype) pairs that convert.
   */
  private def renderConversions(
      model: IslModel,
      objectTypes: Vector[String],
      functions: Vector[FunctionDecl],
      functionParts: Map[String, Int],
      copyFunctions: Map[String, FunctionDecl],
      contextGetters: Map[String, FunctionDecl],
      diagnostics: mutable.ArrayBuffer[String]
  ): (Map[String, String], Set[(String, String)]) =
    val known = objectTypes.toSet
    def converter(from: String, to: String): Option[FunctionDecl] =
      Seq(s"${to}_from_${from.stripPrefix("isl_")}", s"${from}_to_${to.stripPrefix("isl_")}").iterator
        .flatMap(name => functions.find(_.name == name))
        .find(f => f.parameters.size == 1 && Model.objectType(f.parameters.head.cType).contains(from) && Model.objectType(f.result).contains(to))
    val direct = (for
      (from, tos) <- model.supertypes.toVector.sortBy(_._1) if known.contains(from)
      to <- tos if known.contains(to)
    yield
      val function = converter(from, to)
      if function.isEmpty then diagnostics += s"no native conversion from $from to $to: ${scalaTypeName(from)} is not usable as ${scalaTypeName(to)}"
      function.map((from, to) -> _)).flatten.toMap
    val directDefinitions = direct.toVector.sortBy(_._1).flatMap { case ((from, to), function) =>
      val argument = if function.parameters.head.ownership.contains(Ownership.Take) then
        copyFunctions.get(from).map(copy => s"${nativeLibrary(copy.name, functionParts)}.${scalaIdentifier(copy.name)}(value.handle.pointer)")
      else Some("value.handle.pointer")
      (for
        argument <- argument.toRight(s"$from has no copy function")
        context <- contextExpression(from, "value.handle.pointer", contextGetters, functionParts)
      yield to ->
        s"""  /** Convert through `${function.name}`. */
           |  private[isl] def convert(value: ${scalaTypeName(from)}): ${scalaTypeName(to)} =
           |    ${scalaTypeName(to)}.owned(NativeCall.requiredPointer($context, "${function.name}")(${nativeLibrary(function.name, functionParts)}.${scalaIdentifier(function.name)}($argument)))
           |""".stripMargin) match
        case Right(definition) => Some(definition)
        case Left(reason) =>
          diagnostics += s"unsupported conversion ${function.signature}: $reason"
          None
    }
    // Only paths whose every step converts natively.
    val givens = known.toVector.sorted.flatMap { from =>
      model.supertypePaths(from).flatMap { (to, path) =>
        val steps = (from +: path).sliding(2).map(pair => pair(0) -> pair(1)).toVector
        Option.when(known.contains(to) && steps.forall(direct.contains)) {
          val body = steps.foldLeft("value")((inner, step) => s"${scalaTypeName(step._2)}.convert($inner)")
          val via = if path.size > 1 then s" through ${path.init.map(t => s"[[${scalaTypeName(t)}]]").mkString(", ")}" else ""
          (to, from,
            s"""  /** A [[${scalaTypeName(from)}]] is usable as a [[${scalaTypeName(to)}]]$via. */
               |  given Conversion[${scalaTypeName(from)}, ${scalaTypeName(to)}] = value => $body
               |""".stripMargin)
        }
      }
    }
    ((directDefinitions ++ givens.map((to, _, definition) => to -> definition)).groupMap(_._1)(_._2).view.mapValues(_.mkString).toMap,
      givens.map((to, from, _) => from -> to).toSet)

  /** The subclass families of the API's object types; see [[SubclassFamily]]. */
  private final class Hierarchy(families: Vector[SubclassFamily], functions: Vector[FunctionDecl], aliases: Map[String, String]):
    val familyByBase: Map[String, SubclassFamily] = families.map(family => family.base -> family).toMap
    val parentOf: Map[String, String] = families.flatMap(family => family.subclasses.map((subclass, _) => subclass -> family.base)).toMap

    def isBase(cls: String): Boolean = familyByBase.contains(cls)

    def rootOf(cls: String): String = parentOf.get(cls).fold(cls)(rootOf)

    /** Every subclass below `cls`, each followed by its own subclasses. */
    def descendants(cls: String): Vector[String] =
      familyByBase.get(cls).toVector.flatMap(_.subclasses.map(_._1)).flatMap(subclass => subclass +: descendants(subclass))

    /** ISL's rule: a function of `root` belongs to the most specific class whose name prefixes the function's. */
    def owningClass(root: String, function: FunctionDecl): String =
      descendants(root).filter(subclass => function.name.startsWith(subclass + "_")).maxByOption(_.length).getOrElse(root)

    /** A discriminator on a subclass is named after it: `isl_ast_expr_op_get_type` is `AstExprOp.opType`. */
    val methodNames: Map[String, String] = families.flatMap { family =>
      parentOf.get(family.base).map(parent => family.discriminator.name -> (lowerCamel(family.base.stripPrefix(parent + "_")) + "Type"))
    }.toMap

    /**
     * The subclass function that a function of a base class is an alternative name for, according to ISL's manual.
     *
     * `isl_ast_expr_get_id` is an alternative name for `isl_ast_expr_id_get_id`, so `AstExprId.id` replaces it.
     * Names alone cannot decide this: `isl_schedule_node_get_domain` applies to every node, unlike
     * `isl_schedule_node_domain_get_domain`, and the manual does not call either an alternative name.
     */
    def supersededBy(root: String, function: FunctionDecl): Option[FunctionDecl] =
      val owner = owningClass(root, function)
      aliases.get(function.name).flatMap(target => functions.find(_.name == target))
        .filter(target => descendants(owner).contains(owningClass(root, target)))

  /**
   * Pattern support for AST expressions, keyed by C class name.
   *
   * The members are written against the method names the generator derives; the test suite compiles against them.
   */
  private object Patterns:
    val members: Map[String, String] = Map(
      "isl_ast_expr_op" ->
        """  /** The arguments, in order. */
          |  def args: List[AstExpr] = List.tabulate(nArg)(arg)
          |""".stripMargin
    )

    /** Fields matched by `unapply`, as (member, Scala type). */
    private val fields: Map[String, Vector[(String, String)]] = Map(
      "isl_ast_expr_id" -> Vector("id" -> "Id"),
      "isl_ast_expr_int" -> Vector("`val`" -> "Val"),
      "isl_ast_expr_op" -> Vector("opType" -> "AstExprOpType", "args" -> "List[AstExpr]")
    )

    /** Each subclass of these bases matches its arguments as a sequence: `AstExprOpAdd(left, right)`. */
    private val sequences: Map[String, (String, String)] = Map("isl_ast_expr_op" -> ("args", "AstExpr"))

    def extractors(cls: String, hierarchy: Hierarchy): String =
      val className = scalaTypeName(cls)
      val single = fields.get(cls).map { values =>
        val (tpe, value) =
          if values.size == 1 then (values.head._2, s"value.${values.head._1}")
          else (values.map(_._2).mkString("(", ", ", ")"), values.map(v => s"value.${v._1}").mkString("(", ", ", ")"))
        s"""  /** Match by ${values.map(v => s"`${v._1.replace("`", "")}`").mkString(" and ")}. */
           |  def unapply(value: $className): Some[$tpe] = Some($value)
           |""".stripMargin
      }
      val sequence = hierarchy.parentOf.get(cls).filterNot(_ => hierarchy.isBase(cls)).flatMap(sequences.get).map { (member, element) =>
        s"""  /** Match by `$member`. */
           |  def unapplySeq(value: $className): Some[List[$element]] = Some(value.$member)
           |""".stripMargin
      }
      (single ++ sequence).mkString

  /** How an object passed to a callback reaches the closure. */
  private enum CallbackArgument:
    /** `__isl_take`: ISL hands its reference to the closure. */
    case Taken(objectType: String)
    /** `__isl_keep`, or unannotated: ISL keeps its reference, so the closure gets a copy it owns. */
    case Copied(objectType: String, copy: FunctionDecl)
    /** No copy function: valid only while the callback runs. */
    case Borrowed(objectType: String, reason: String)

  /**
   * The ownership of argument `index` of `callback`; None unless it is an object.
   *
   * A taken object without a copy function stays borrowed: the closure must hand it back, as `print_for`
   * returns the printer it received, and ISL must remain its only owner.
   */
  private def callbackArgumentOwnership(callback: Parameter, index: Int, copyFunctions: Map[String, FunctionDecl]): Option[CallbackArgument] =
    callback.cType.callbackParameters.lift(index).flatMap(Model.objectType).map { objectType =>
      (callback.callbackOwnership.lift(index).flatten, copyFunctions.get(objectType)) match
        case (Some(Ownership.Take), Some(_)) => CallbackArgument.Taken(objectType)
        case (Some(Ownership.Take), None) => CallbackArgument.Borrowed(objectType, "taken but has no copy function: the closure must return it")
        case (_, Some(copy)) => CallbackArgument.Copied(objectType, copy)
        case (_, None) => CallbackArgument.Borrowed(objectType, "kept but has no copy function: valid only during the callback")
    }

  /** Callback arguments that are not plain owned values, or whose ownership ISL does not annotate. */
  private def callbackOwnershipDiagnostics(functions: Vector[FunctionDecl], copyFunctions: Map[String, FunctionDecl]): Vector[String] =
    for
      function <- functions
      callback <- function.parameters if callback.cType.isCallback
      index <- callback.cType.callbackParameters.indices
      ownership <- callbackArgumentOwnership(callback, index, copyFunctions).toVector
      message <- (ownership match
        case CallbackArgument.Borrowed(objectType, reason) => Vector(s"$objectType $reason")
        case _ => Vector.empty) ++
        Option.when(callback.callbackOwnership.lift(index).flatten.isEmpty)("has no ownership annotation: copied")
    yield s"callback argument ${index + 1} of ${callback.name} in ${function.name}: $message"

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
      .map(part => part.head.toUpper + part.tail).mkString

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
