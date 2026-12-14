package com.github.papychacal.isl

import org.junit.runner.JUnitCore

/** Runs the test suites with JUnit; built as a GraalVM native executable by `graal.nativeImage`. */
object NativeImageTests:
  private val suites: Seq[Class[?]] = Seq(
    classOf[ApiSuite],
    classOf[CallbackSuite],
    classOf[ConversionSuite],
    classOf[EqualitySuite],
    classOf[ErrorSuite],
    classOf[HierarchySuite],
    classOf[IdSuite],
    classOf[InteropSuite],
    classOf[LifetimeSuite],
    classOf[ListSuite],
    classOf[RuntimeSuite],
    classOf[SetSuite]
  )

  def main(args: Array[String]): Unit =
    val core = JUnitCore()
    core.addListener(org.junit.internal.TextListener(System.out))
    val result = core.run(suites*)
    System.exit(if result.wasSuccessful then 0 else 1)
