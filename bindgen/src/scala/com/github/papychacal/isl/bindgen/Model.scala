package com.github.papychacal.isl.bindgen

import java.nio.file.Path

enum Ownership:
  case Give, Take, Keep, Null

final case class SourceLocation(file: Path, line: Int, column: Int):
  def display(root: Path): String =
    val absolute = file.toAbsolutePath.normalize
    val base = root.toAbsolutePath.normalize
    val shown = if absolute.startsWith(base) then base.relativize(absolute) else absolute
    s"$shown:$line"

final case class CType(
    spelling: String,
    canonical: String,
    kind: String,
    pointee: Option[CType] = None,
    callbackResult: Option[CType] = None,
    callbackParameters: Vector[CType] = Vector.empty
):
  def isPointer: Boolean = pointee.nonEmpty
  def isCallback: Boolean = callbackResult.nonEmpty

final case class Parameter(
    name: String,
    cType: CType,
    ownership: Option[Ownership],
    annotations: Set[String],
    /** For a callback, the ownership annotation of each of its own parameters: `__isl_take` or `__isl_keep`. */
    callbackOwnership: Vector[Option[Ownership]] = Vector.empty
)

final case class FunctionDecl(
    usr: String,
    name: String,
    result: CType,
    parameters: Vector[Parameter],
    annotations: Set[String],
    comment: Option[String],
    location: SourceLocation,
    isDefinition: Boolean,
    definition: Option[SourceLocation] = None
):
  def signature: String =
    s"${result.canonical} ${name}(${parameters.map(_.cType.canonical).mkString(",")})"

  def resultOwnership: Option[Ownership] = Model.annotationOwnership(annotations)
  def exported: Boolean = annotations.contains("isl_export")
  def constructor: Boolean = annotations.contains("isl_constructor")

final case class EnumValue(name: String, value: Long, comment: Option[String])

final case class EnumDecl(
    name: String,
    values: Vector[EnumValue],
    comment: Option[String],
    location: SourceLocation
)

final case class TypedefDecl(
    name: String,
    underlying: CType,
    comment: Option[String],
    location: SourceLocation
)

final case class Diagnostic(message: String, severity: Int)

/**
 * Subclasses of `base` told apart at run time by `discriminator`, a function marked `__isl_subclass(base)`.
 *
 * `root` is the C object type all of them share: `isl_ast_expr` for the families `isl_ast_expr` and
 * `isl_ast_expr_op`. Each subclass is named after a value of the discriminator's enum, as in ISL's own
 * C++ bindings: `isl_ast_expr_op_add`.
 */
final case class SubclassFamily(
    base: String,
    root: String,
    discriminator: FunctionDecl,
    subclasses: Vector[(String, Long)]
)

final case class IslModel(
    functions: Vector[FunctionDecl],
    enums: Vector[EnumDecl],
    typedefs: Vector[TypedefDecl],
    diagnostics: Vector[Diagnostic],
    /** Functions the manual calls an alternative name for another function; see [[IslManual]]. */
    aliases: Map[String, String] = Map.empty,
    /** The direct supertypes of an object type, from `struct __isl_subclass(super) isl_type`: a set is usable as a union set. */
    supertypes: Map[String, Vector[String]] = Map.empty
):
  lazy val objectTypes: Set[String] =
    typedefs.iterator
      .filter(t => t.name.startsWith("isl_") && t.underlying.canonical.startsWith("struct isl_"))
      .map(_.name)
      .toSet ++
      functions.iterator.flatMap(f => f.result +: f.parameters.map(_.cType)).flatMap(Model.objectType).toSet

  /** Object types that some other object type is usable as. */
  lazy val typesWithSubtypes: Set[String] = supertypes.valuesIterator.flatten.toSet

  /** Every supertype of `objectType`, each with its shortest path of direct supertypes, nearest first. */
  def supertypePaths(objectType: String): Vector[(String, Vector[String])] =
    val paths = scala.collection.mutable.LinkedHashMap.empty[String, Vector[String]]
    var frontier = Vector(objectType -> Vector.empty[String])
    while frontier.nonEmpty do
      frontier = frontier.flatMap { (current, path) =>
        supertypes.getOrElse(current, Vector.empty).filterNot(paths.contains).map { next =>
          paths(next) = path :+ next
          next -> (path :+ next)
        }
      }.distinctBy(_._1)
    paths.toVector

  lazy val subclassFamilies: Vector[SubclassFamily] =
    functions.flatMap { function =>
      for
        base <- function.annotations.collectFirst { case Model.SubclassAnnotation(base) => base }
        root <- function.parameters.headOption.flatMap(p => Model.objectType(p.cType))
        enumName <- Option(function.result.canonical.trim).filter(_.startsWith("enum ")).map(_.stripPrefix("enum "))
        enumDecl <- enums.find(_.name == enumName)
      yield
        val values = enumDecl.values.filterNot(v => v.value == -1 && v.name.endsWith("_error")).distinctBy(_.value)
        SubclassFamily(base, root, function, values.map(v => v.name -> v.value))
    }

object Model:
  val SubclassAnnotation = "isl_subclass\\(([A-Za-z0-9_]+)\\)".r

  def annotationOwnership(annotations: Set[String]): Option[Ownership] =
    if annotations.contains("isl_give") then Some(Ownership.Give)
    else if annotations.contains("isl_take") then Some(Ownership.Take)
    else if annotations.contains("isl_keep") then Some(Ownership.Keep)
    else if annotations.contains("isl_null") then Some(Ownership.Null)
    else None

  def objectType(cType: CType): Option[String] =
    Option.unless(cType.isCallback)(cType).flatMap(_.pointee)
      .map(_.canonical.stripPrefix("const ").trim)
      .filter(_.matches("struct isl_[A-Za-z0-9_]+"))
      .map(_.stripPrefix("struct "))
