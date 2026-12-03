/*
 * Zinc - The incremental compiler for Scala.
 * Copyright Scala Center, Lightbend, and Mark Harrah
 *
 * Licensed under Apache License 2.0
 * SPDX-License-Identifier: Apache-2.0
 *
 * See the NOTICE file distributed with this work for
 * additional information regarding copyright ownership.
 */

package sbt.inc

import hedgehog.{ sbt as _, * }
import hedgehog.runner.*
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.Optional
import scala.util.Using
import sbt.internal.inc.*
import sbt.internal.inc.HedgehogSupport.withTempDir
import sbt.io.IO
import xsbti.compile.{ ClasspathOptionsUtil, IncOptions, Output }

object CompilerBridgeSourcesSpec extends Properties with BaseCompilerSpec:
  override def tests: List[Test] = List(
    example("compile a Scala project with the Scala 3 bridge built from Java sources", javaBridge),
    example("compile mutually dependent Scala and Java bridge sources", mixedBridge),
  )

  private def javaBridge: Result = withTempDir: dir =>
    import ZincBuildInfo.{ bridgeSourceArtifacts, bridgeSourceVersion }
    val (sources, jars) = bridgeSourceArtifacts.partition(_.getName.endsWith("-sources.jar"))
    val target = dir.resolve("bridge.jar")
    val (interfaces, scalaJars) = jars.partition(_.getName.startsWith("compiler-interface"))
    val bridge = ScalaBridge(bridgeSourceVersion, scalaJars, Right(target.toFile))
    val instance =
      new ConstantBridgeProvider(List(bridge), dir).fetchScalaInstance(bridge.version, log)
    val raw = new RawCompiler(instance, ClasspathOptionsUtil.autoNoboot(instance.version), log)
    AnalyzingCompiler.compileSources(
      sources.map(_.toPath),
      target,
      interfaces.map(_.toPath),
      "scala3-sbt-bridge",
      raw,
      log
    )

    Files.writeString(dir.resolve("Example.scala"), "class Example")
    val project = ProjectSetup.simple(dir, Seq("Example.scala"))
    val compiler = project.createCompiler(bridge.version, instance, target, IncOptions.of(), log)
    withCompiler(compiler): comp =>
      comp.doCompile(in =>
        in.withOptions(
          in.options.withEarlyOutput(Optional.empty[Output]).withScalacOptions(Array.empty)
        )
      )
      assertExists(comp.output.resolve("Example.class"))

  private def mixedBridge: Result = withTempDir: dir =>
    val scala = Files.writeString(
      dir.resolve("ScalaPart.scala"),
      "class ScalaPart { def base: Int = 41; def answer: Int = JavaPart.increment(this) }",
    )
    val java = Files.writeString(
      dir.resolve("JavaPart.java"),
      "public class JavaPart { public static int increment(ScalaPart s) { return s.base() + 1; } }",
    )
    val sources = dir.resolve("sources.jar")
    IO.zip(List(scala, java).map(p => p.toFile -> p.getFileName.toString), sources.toFile, Some(0L))
    val target = dir.resolve("bridge.jar")
    val instance = scalaInstance(scalaVersion, dir, log)
    val raw = new RawCompiler(instance, ClasspathOptionsUtil.autoNoboot(instance.version), log)
    AnalyzingCompiler.compileSources(List(sources), target, Nil, "mixed-bridge", raw, log)
    Using.resource(new URLClassLoader(Array(target.toUri.toURL), instance.loader)): loader =>
      val clazz = loader.loadClass("ScalaPart")
      val answer = clazz.getMethod("answer").invoke(clazz.getConstructor().newInstance())
      answer ==== Integer.valueOf(42)
end CompilerBridgeSourcesSpec
