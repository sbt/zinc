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

package sbt
package internal
package inc

import java.lang.reflect.InvocationTargetException
import java.nio.file.Path
import java.net.URLClassLoader
import java.util.{ Optional, ServiceLoader }

import sbt.util.{ InterfaceUtil, Logger }
import sbt.io.syntax.*
import sbt.internal.inc.classpath.ClassLoaderCache
import sbt.internal.inc.javac.JavaCompiler as ZincJavaCompiler
import sbt.internal.util.ManagedLogger
import xsbti.{
  AnalysisCallback,
  FileConverter,
  InteractiveConsoleFactory,
  Reporter,
  Logger as xLogger,
  VirtualFile
}
import xsbti.compile.*
import scala.language.existentials

/**
 * Implement a cached incremental `ScalaCompiler` that has been instrumented
 * with the dependency analysis plugin to do incremental compilation.
 *
 * @param scalaInstance The Scala instance to be used for the compiler.
 * @param provider The manager and provider of cached compilers.
 * @param classpathOptions The classpath options for the Scala compiler.
 * @param onArgsHandler Handler that will handle arguments.
 * @param classLoaderCache
 */
final class AnalyzingCompiler(
    // This scala instance refers to the interface
    val scalaInstance: xsbti.compile.ScalaInstance,
    val provider: CompilerBridgeProvider,
    override val classpathOptions: ClasspathOptions,
    onArgsHandler: Seq[String] => Unit,
    val classLoaderCache: Option[ClassLoaderCache]
) extends ScalaCompiler:

  /** Mechanism to work with compiler arguments. */
  private val compArgs = new CompilerArguments(scalaInstance, classpathOptions)

  def onArgs(f: Seq[String] => Unit): AnalyzingCompiler =
    new AnalyzingCompiler(scalaInstance, provider, classpathOptions, f, classLoaderCache)

  def withClassLoaderCache(classLoaderCache: ClassLoaderCache) =
    new AnalyzingCompiler(
      scalaInstance,
      provider,
      classpathOptions,
      onArgsHandler,
      Some(classLoaderCache)
    )

  override def compile(
      sources: Array[VirtualFile],
      classpath: Array[VirtualFile],
      converter: FileConverter,
      changes: DependencyChanges,
      options: Array[String],
      output: Output,
      callback: AnalysisCallback,
      reporter: Reporter,
      progressOpt: Optional[CompileProgress],
      log: xLogger
  ): Unit =
    val progress = if progressOpt.isPresent then progressOpt.get else IgnoreProgress
    val cp = classpath.map(converter.toPath).toIndexedSeq
    val arguments = compArgs.makeArguments(Nil, cp, options.toIndexedSeq, log).toArray
    // hold reference to compiler bridge class loader to prevent its being evicted
    // from the compiler cache (sbt/zinc#914)
    val loader = getCompilerLoader(log)

    loadService(classOf[CompilerInterface2], loader) match
      case Some(intf) =>
        intf.run(sources, changes, arguments, output, callback, reporter, progress, log)
      case _ =>
        // fall back to old reflection if CompilerInterface2 is not supported
        val compilerBridgeClassName = "xsbt.CompilerInterface"
        val (bridge, bridgeClass) = bridgeInstance(compilerBridgeClassName, loader)
        val compiler = invoke(bridge, bridgeClass, "newCompiler", log)(
          classOf[Array[String]],
          classOf[Output],
          classOf[xLogger],
          classOf[Reporter]
        )(arguments, output, log, reporter).asInstanceOf[CachedCompiler]
        val fileSources: Array[File] = sources.map(converter.toPath(_).toFile)
        try
          invoke(bridge, bridgeClass, "run", log)(
            classOf[Array[File]],
            classOf[DependencyChanges],
            classOf[AnalysisCallback],
            classOf[xLogger],
            classOf[Reporter],
            classOf[CompileProgress],
            classOf[CachedCompiler]
          )(fileSources, changes, callback, log, reporter, progress, compiler)
          ()
        finally
          compiler match
            case c: java.io.Closeable => c.close()
            case _                    =>
    end match
  end compile

  def doc(
      sources: Seq[VirtualFile],
      classpath: Seq[VirtualFile],
      converter: FileConverter,
      outputDirectory: Path,
      options: Seq[String],
      maximumErrors: Int,
      log: ManagedLogger
  ): Unit =
    val reporter = new ManagedLoggedReporter(maximumErrors, log)
    doc(sources, classpath, converter, outputDirectory, options, log, reporter)

  def doc(
      sources: Seq[VirtualFile],
      classpath: Seq[VirtualFile],
      converter: FileConverter,
      outputDirectory: Path,
      options: Seq[String],
      log: Logger,
      reporter: Reporter
  ): Unit =
    val cp = classpath.map(converter.toPath)
    // hold reference to compiler bridge class loader to prevent its being evicted
    // from the compiler cache (sbt/zinc#914)
    val loader = getAllJarLoader(log)
    loadService(classOf[ScaladocInterface2], loader) match
      case Some(intf) =>
        val arguments =
          compArgs.makeArguments(Nil, cp, Some(outputDirectory), options, log)
        onArgsHandler(arguments)
        intf.run(sources.toArray, arguments.toArray[String], log, reporter)
      case _ =>
        loadService(classOf[ScaladocInterface1], loader) match
          case Some(intf) =>
            val fileSources: Seq[Path] = sources.map(converter.toPath(_))
            val arguments =
              compArgs.makeArguments(fileSources, cp, Some(outputDirectory), options, log)
            onArgsHandler(arguments)
            intf.run(arguments.toArray[String], log, reporter)
          case _ =>
            // fall back to old reflection
            val scaladocBridgeClassName = "xsbt.ScaladocInterface"
            val (bridge, bridgeClass) = bridgeInstance(scaladocBridgeClassName, loader)
            val fileSources: Seq[Path] = sources.map(converter.toPath(_))
            val arguments =
              compArgs.makeArguments(fileSources, cp, Some(outputDirectory), options, log)
            onArgsHandler(arguments)
            invoke(bridge, bridgeClass, "run", log)(
              classOf[Array[String]],
              classOf[xLogger],
              classOf[Reporter]
            )(arguments.toArray[String], log, reporter)
    end match
    ()
  end doc

  def console(
      classpath: Seq[VirtualFile],
      converter: FileConverter,
      options: Seq[String],
      initialCommands: String,
      cleanupCommands: String,
      log: Logger
  )(loader: Option[ClassLoader] = None, bindings: Seq[(String, Any)] = Nil): Unit =
    val (classpathString, bootClasspath) = consoleClasspaths(classpath, converter, options, log)
    onArgsHandler(consoleCommandArguments(options, bootClasspath, classpathString, log))
    val (names, values0) = bindings.unzip
    val values = values0.toArray[Any].asInstanceOf[Array[AnyRef]]
    // hold reference to compiler bridge class loader to prevent its being evicted
    // from the compiler cache (sbt/zinc#914)
    val classLoader = getAllJarLoader(log)

    loadService(classOf[ConsoleInterface1], classLoader) match
      case Some(intf) =>
        intf.run(
          options.toArray[String]: Array[String],
          bootClasspath,
          classpathString,
          initialCommands,
          cleanupCommands,
          loader.orNull,
          names.toArray[String],
          values,
          log
        )
      case _ =>
        // fall back to old reflection if ConsoleInterface1 is not supported
        val consoleBridgeClassName = "xsbt.ConsoleInterface"
        val (bridge, bridgeClass) = bridgeInstance(consoleBridgeClassName, classLoader)
        invoke(bridge, bridgeClass, "run", log)(
          classOf[Array[String]],
          classOf[String],
          classOf[String],
          classOf[String],
          classOf[String],
          classOf[ClassLoader],
          classOf[Array[String]],
          classOf[Array[Any]],
          classOf[xLogger]
        )(
          options.toArray[String]: Array[String],
          bootClasspath,
          classpathString,
          initialCommands,
          cleanupCommands,
          loader.orNull,
          names.toArray[String],
          values.toArray[Any],
          log
        )
    end match
    ()
  end console

  /**
   * The console bridge applies `bootClasspath` on top of the parsed options, so an empty
   * string is passed when the client already specified one (sbt/zinc#348).
   */
  private def consoleClasspaths(
      classpath: Seq[VirtualFile],
      converter: FileConverter,
      options: Seq[String],
      log: Logger
  ): (String, String) =
    val cp = classpath map { converter.toPath }
    val classpathString = CompilerArguments.absString(compArgs.finishClasspath(cp))
    val bootClasspath =
      if !classpathOptions.autoBoot then ""
      else if CompilerArguments.explicitBootClasspath(options).isDefined then
        log.warn(CompilerArguments.ExplicitBootClasspathWarning)
        ""
      else compArgs.createBootClasspathFor(cp)
    (classpathString, bootClasspath)

  def consoleCommandArguments(
      classpath: Seq[VirtualFile],
      converter: FileConverter,
      options: Seq[String],
      log: Logger
  ): Seq[String] =
    val (classpathString, bootClasspath) = consoleClasspaths(classpath, converter, options, log)
    consoleCommandArguments(options, bootClasspath, classpathString, log)

  private def consoleCommandArguments(
      options: Seq[String],
      bootClasspath: String,
      classpathString: String,
      log: Logger
  ): Seq[String] =
    // hold reference to compiler bridge class loader to prevent its being evicted
    // from the compiler cache (sbt/zinc#914)
    val loader = getCompilerLoader(log)
    val argsObj = loadService(classOf[ConsoleInterface1], loader) match
      case Some(intf) =>
        intf.commandArguments(options.toArray[String], bootClasspath, classpathString, log)
      case _ =>
        val consoleBridgeClassName = "xsbt.ConsoleInterface"
        val (bridge, bridgeClass) = bridgeInstance(consoleBridgeClassName, loader)
        invoke(bridge, bridgeClass, "commandArguments", log)(
          classOf[Array[String]],
          classOf[String],
          classOf[String],
          classOf[xLogger]
        )(options.toArray[String], bootClasspath, classpathString, log)
    argsObj.asInstanceOf[Array[String]].toSeq
  end consoleCommandArguments

  def interactiveConsole(
      classpath: Seq[VirtualFile],
      converter: FileConverter,
      options: Seq[String],
      initialCommands: String,
      cleanupCommands: String,
      log: Logger
  )(
      loader: Option[ClassLoader] = None,
      bindings: Seq[(String, AnyRef)] = Nil
  ): xsbti.InteractiveConsoleInterface =
    val (classpathString, bootClasspath) = consoleClasspaths(classpath, converter, options, log)
    onArgsHandler(consoleCommandArguments(options, bootClasspath, classpathString, log))
    val (names, values0) = bindings.unzip
    val values = values0.toArray[Any].asInstanceOf[Array[AnyRef]]
    // hold reference to compiler bridge class loader to prevent its being evicted
    // from the compiler cache (sbt/zinc#914)
    val classLoader = getCompilerLoader(log)
    loadService(classOf[InteractiveConsoleFactory], classLoader) match
      case Some(intf) =>
        intf.createConsole(
          options.toArray[String]: Array[String],
          bootClasspath,
          classpathString,
          initialCommands,
          cleanupCommands,
          InterfaceUtil.toOptional(loader),
          names.toArray[String],
          values,
          log
        )
      case _ =>
        sys.error(s"xsbti.InteractiveConsoleFactory service was not found")
  end interactiveConsole

  // see https://docs.oracle.com/javase/8/docs/api/java/util/ServiceLoader.html
  private def loadService[A](cls: Class[A], loader: ClassLoader): Option[A] =
    import scala.jdk.CollectionConverters.*
    val sl = ServiceLoader.load(cls, loader)
    val list = sl.iterator.asScala.toList
    list.lastOption

  private def bridgeInstance(bridgeClassName: String, loader: ClassLoader): (AnyRef, Class[?]) =
    val bridgeClass = getBridgeClass(bridgeClassName, loader)
    (bridgeClass.getDeclaredConstructor().newInstance().asInstanceOf[AnyRef], bridgeClass)

  private def invoke(bridge: AnyRef, bridgeClass: Class[?], methodName: String, log: Logger)(
      argTypes: Class[?]*
  )(args: AnyRef*): AnyRef =
    val method = bridgeClass.getMethod(methodName, argTypes*)
    try method.invoke(bridge, args*)
    catch
      case e: InvocationTargetException =>
        e.getCause match
          case c: xsbti.CompileFailed =>
            throw new CompileFailed(c.arguments, c.toString, c.problems)
          case t => throw t

  private def getCompilerLoader(log: Logger): ClassLoader =
    // could crash if the `CompilerBridge` tries to load classes
    // that are not in `scalaInstance.compilerJars`
    getDualLoader(scalaInstance.compilerJars.toList, scalaInstance.loaderCompilerOnly, log)

  private def getAllJarLoader(log: Logger): ClassLoader =
    getDualLoader(scalaInstance.allJars.toList, scalaInstance.loader, log)

  private def getDualLoader(
      scalaJars: List[File],
      scalaLoader: ClassLoader,
      log: Logger
  ): ClassLoader =
    val compilerBridgeJar = provider.fetchCompiledBridge(scalaInstance, log)
    def createCompilerBridgeLoader =
      new URLClassLoader(
        Array(compilerBridgeJar.toURI.toURL),
        createDualLoader(scalaLoader, getClass.getClassLoader)
      )

    classLoaderCache match
      case Some(cache) =>
        cache.cachedCustomClassloader(
          compilerBridgeJar :: scalaJars,
          () => createCompilerBridgeLoader
        )
      case None => createCompilerBridgeLoader

  private def getBridgeClass(name: String, loader: ClassLoader) =
    Class.forName(name, true, loader)

  protected def createDualLoader(
      scalaLoader: ClassLoader,
      sbtLoader: ClassLoader
  ): ClassLoader =
    val xsbtiFilter = (name: String) => name.startsWith("xsbti.")
    val notXsbtiFilter = (name: String) => !xsbtiFilter(name)
    new classpath.DualLoader(
      scalaLoader,
      notXsbtiFilter,
      _ => true,
      sbtLoader,
      xsbtiFilter,
      _ => false
    )

  override def toString = s"Analyzing compiler (Scala ${scalaInstance.actualVersion})"
end AnalyzingCompiler

object AnalyzingCompiler:
  import sbt.io.IO.{ copy, zip, unzip, withTemporaryDirectory }

  /**
   * Compile a Scala bridge from the sources of the compiler as follows:
   *   1. Extract sources from source jars.
   *   2. Compile them with the `xsbti` interfaces on the classpath.
   *   3. Package the compiled classes and generated resources into a JAR.
   *
   * The Scala build depends on some details of this method, please check
   * <a href="https://github.com/jsuereth/scala/commit/3431860048df8d2a381fb85a526097e00154eae0">
   * this link for more information</a>.
   *
   * This method is invoked by build tools to compile the compiler bridge
   * for Scala versions in which they are not present (e.g. every time a new
   * Scala version is installed in your system).
   */
  def compileSources(
      sourceJars: Iterable[Path],
      targetJar: Path,
      xsbtiJars: Iterable[Path],
      id: String,
      compiler: RawCompiler,
      log: Logger
  ): Unit =
    val isSource = (f: Path) => isSourceName(f.getFileName.toString)
    def keepIfSource(files: Set[Path]): Set[Path] =
      if files.exists(isSource) then files else Set.empty

    // Generate jar from compilation dirs, the resources and a target name.
    def generateJar(outputDir: File, dir: File, resources: Seq[File], targetJar: File) =
      import sbt.io.Path.*
      copy(resources.pair(rebase(dir, outputDir)))
      val toBeZipped = outputDir.allPaths.pair(relativeTo(outputDir), errorIfNone = false)
      zip(toBeZipped, targetJar, Some(0L))

    def handleCompilationError(compilation: => Unit) =
      try compilation
      catch
        case e: xsbti.CompileFailed =>
          val msg = s"Error compiling the sbt component '$id'"
          throw new CompileFailed(e.arguments, msg, e.problems)

    withTemporaryDirectory { dir =>
      // Extract the sources to be compiled
      val extractedSources: Seq[Path] = sourceJars
        .foldLeft(Set.empty[Path]) { (extracted, sourceJar) =>
          extracted ++ keepIfSource(unzip(sourceJar.toFile, dir).map(_.toPath))
        }
        .toSeq
      val (sourceFiles, resources) = extractedSources.partition(isSource)
      withTemporaryDirectory { outputDirectory =>
        val scalaVersion = compiler.scalaInstance.actualVersion
        val msg = s"Non-compiled module '$id' for Scala $scalaVersion. Compiling..."
        log.info(msg)
        val start = System.currentTimeMillis
        handleCompilationError {
          val restClasspath = xsbtiJars.toSeq ++ sourceJars
          val (javaSources, scalaSources) =
            sourceFiles.partition(_.getFileName.toString.endsWith(".java"))
          val output = outputDirectory.toPath
          if scalaSources.nonEmpty then
            val classpath = compiler.scalaInstance.libraryJars.map(_.toPath) ++ restClasspath
            compiler(sourceFiles, classpath.toIndexedSeq, output, "-nowarn" :: Nil)
          if javaSources.nonEmpty then
            val classpath =
              (output +: restClasspath) ++ compiler.scalaInstance.allJars.map(_.toPath)
            val options = Array("-nowarn", "-classpath", CompilerArguments.absString(classpath))
            val reporter =
              ReporterManager.getReporter(log, ReporterManager.getDefaultReporterConfig)
            val javac = ZincJavaCompiler.local.getOrElse(ZincJavaCompiler.fork())
            val success = javac.run(
              javaSources.map(PlainVirtualFile(_)).toArray,
              options,
              CompileOutput(output),
              IncToolOptions.of(Optional.empty[ClassFileManager](), false),
              reporter,
              log
            )
            if !success then
              throw new CompileFailed(
                options,
                "javac returned non-zero exit code",
                reporter.problems()
              )
          end if

          val end = (System.currentTimeMillis - start) / 1000.0
          log.info(s"  Compilation completed in ${end}s.")
        }

        // Create a jar out of the generated class files
        generateJar(outputDirectory, dir, resources.map(_.toFile), targetJar.toFile)
      }
    }
  end compileSources

  private def isSourceName(name: String): Boolean =
    name.endsWith(".scala") || name.endsWith(".java")
end AnalyzingCompiler

private object IgnoreProgress extends CompileProgress
