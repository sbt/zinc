import ZincBuildUtil.*
import Dependencies.*
import localzinc.Scripted, Scripted.*
import com.typesafe.tools.mima.core.*, ProblemFilters.*
import sbt.util.Digest

def zincRootPath: File = file(sys.props.getOrElse("sbtzinc.path", ".")).getCanonicalFile
def internalPath = zincRootPath / "internal"

def mimaSettings: Seq[Setting[?]] = Seq(
  mimaPreviousArtifacts := {
    val pre140 = Set(
      "1.0.0",
      "1.0.1",
      "1.0.2",
      "1.0.3",
      "1.0.4",
      "1.0.5",
      "1.1.0",
      "1.1.1",
      "1.1.2",
      "1.1.3",
      "1.2.0",
      "1.2.1",
      "1.2.2",
      "1.3.0",
    )
    val post140: Set[String] = Set(
      "1.4.0",
      "1.5.0",
      "1.6.0",
      "1.7.0",
      "1.8.0",
      "1.9.0",
      "1.10.0",
    )
    val versions =
      if scalaVersion.value.startsWith("2.12.") then pre140 ++ post140
      else post140
    val cross = if crossPaths.value then CrossVersion.binary else CrossVersion.disabled
    versions.map(version => (organization.value %% moduleName.value % version).cross(cross))
  },
)

ThisBuild / version := {
  val old = (ThisBuild / version).value
  nightlyVersion match
    case Some(v) => v
    case _       =>
      if (ThisBuild / isSnapshot).value then "2.0.0-M9-SNAPSHOT"
      else old
}
ThisBuild / versionScheme := Some("early-semver")
ThisBuild / organization := "org.scala-sbt"
ThisBuild / licenses := List(("Apache-2.0", uri("https://www.apache.org/licenses/LICENSE-2.0")))
ThisBuild / scalafmtOnCompile := !(Global / insideCI).value
ThisBuild / Test / scalafmtOnCompile := !(Global / insideCI).value
ThisBuild / scmInfo := Some(
  ScmInfo(uri("https://github.com/sbt/zinc"), "git@github.com:sbt/zinc.git")
)
ThisBuild / description := "Incremental compiler of Scala"
ThisBuild / homepage := Some(uri("https://github.com/sbt/zinc"))
ThisBuild / developers := List(
  Developer("harrah", "Mark Harrah", "@harrah", uri("https://github.com/harrah")),
  Developer("eed3si9n", "Eugene Yokota", "@eed3si9n", uri("http://eed3si9n.com/")),
  Developer("dwijnand", "Dale Wijnand", "@dwijnand", uri("https://github.com/dwijnand")),
  Developer(
    "gkossakowski",
    "Grzegorz Kossakowski",
    "@gkossakowski",
    uri("https://github.com/gkossakowski")
  ),
  Developer("jvican", "Jorge Vicente Cantero", "@jvican", uri("https://github.com/jvican")),
  Developer("Duhemm", "Martin Duhem", "@Duhemm", uri("https://github.com/Duhemm")),
)
ThisBuild / pomIncludeRepository := (_ => false) // drop repos other than Maven Central from POM
ThisBuild / publishTo := {
  val centralSnapshots = "https://central.sonatype.com/repository/maven-snapshots/"
  if isSnapshot.value then Some("central-snapshots" at centralSnapshots)
  else localStaging.value
}
ThisBuild / mimaPreviousArtifacts := Set.empty
// limit the number of concurrent test so testQuick works
Global / concurrentRestrictions += Tags.limit(Tags.Test, 4)
// Global / semanticdbVersion := "4.5.9"
ThisBuild / Test / fork := true

def baseSettings: Seq[Setting[?]] = Seq(
  compile / javacOptions ++= Seq("-Xlint", "-Xlint:-serial"),
  Test / publishArtifact := false,
  Compile / compile / scalacOptions ++= {
    scalaBinaryVersion.value match
      case "3" =>
        Seq(
          "-Werror",
        )
      case _ =>
        Nil
  },
  scalacOptions ++= {
    scalaBinaryVersion.value match
      case "2.10" | "2.11" =>
        Seq("-target:jvm-1.8")
      case "3" =>
        Nil
      case _ =>
        Seq("-release:8")
  },
  semanticdbCompilerPlugin := {
    ("org.scalameta" % "semanticdb-scalac" % semanticdbVersion.value)
      .cross(CrossVersion.full)
  },
)

def addBaseSettingsAndTestDeps(p: Project): Project =
  p.settings(baseSettings).configure(addTestDependencies)

// zincRoot is now only 2.12 (2.11.x is not supported anymore)
lazy val aggregated: Seq[ProjectReference] = compilerInterface.projectRefs ++
  compilerBridge.projectRefs ++
  zincApiInfo.projectRefs ++
  zincBenchmarks.projectRefs ++
  zincClasspath.projectRefs ++
  zincClassfile.projectRefs ++
  zincCompileCore.projectRefs ++
  zincCore.projectRefs ++
  zincPersist.projectRefs ++
  zincTesting.projectRefs ++
  zinc.projectRefs

lazy val zincRoot: Project = (project in file("."))
  .aggregate(aggregated*)
  .settings(
    baseSettings,
    name := "zinc Root",
    mimaPreviousArtifacts := Set.empty,
    scriptedBufferLog := true,
    scripted := scriptedTask.evaluated,
    scripted / watchTriggers += baseDirectory.value.toGlob / "zinc" / "src" / "sbt-test" / **,
    Scripted.scriptedSource := (zinc3 / sourceDirectory).value / "sbt-test",
    Scripted.scriptedCompileToJar := false,
    Scripted.scriptedParallelism := java.lang.Runtime.getRuntime.availableProcessors(),
    publish / skip := true,
    commands += Command.command("release") { state =>
      "clean" :: "+compile" :: "+publishSigned" :: "reload" :: state
    }, // clean is required b/c the version is generated in properties file
    crossScalaVersions := Nil,
    publishBridges := Def.task(()).dependsOn(bridges*).value,
    crossTestBridges := Def.uncached {
      (compilerBridgeTest.jvm(scala3) / Test / testFull).dependsOn(publishBridges).value
      ()
    }
  )

def mapBuildInfoKey[A1, A2: sbtbuildinfo.PluginCompat.Manifest](
    key: SettingKey[A1],
    name: String
)(f: A1 => A2): sbtbuildinfo.Entry[A2] =
  BuildInfoKey.map(key)(value => name -> f(value._2))

inline def mapBuildInfoKey[A1, A2: sbtbuildinfo.PluginCompat.Manifest](
    inline key: TaskKey[A1],
    name: String
)(f: A1 => A2): sbtbuildinfo.Entry[A2] =
  BuildInfoKey.map(key)(value => name -> f(value._2))

lazy val zinc = (projectMatrix in (zincRootPath / "zinc"))
  .dependsOn(
    zincCore,
    zincPersist,
    zincCompileCore,
    zincClassfile,
    zincTesting % Test
  )
  .enablePlugins(BuildInfoPlugin)
  .settings(
    name := "zinc",
    exportJars := false,
    bridgeTestDigests,
    Test / resourceGenerators ++= Seq(
      (jar1 / genTestResTask).taskValue,
      (jar2 / genTestResTask).taskValue,
      (classesDep1 / genTestResTask).taskValue
    ),
    Compile / buildInfo := Def.uncached(Nil), // Only generate build info for tests
    BuildInfoPlugin.buildInfoScopedSettings(Test),
    Test / buildInfoPackage := "sbt.internal.inc",
    Test / buildInfoObject := "ZincBuildInfo",
    Test / buildInfoKeys := {
      val converter = fileConverter.value
      List[BuildInfoKey](
        mapBuildInfoKey(compilerBridge210 / scalaVersion, "scalaVersion210")(identity),
        mapBuildInfoKey(compilerBridge210 / scalaInstance, "scalaJars210")(_.allJars.toList),
        mapBuildInfoKey(compilerBridge210 / Compile / classDirectory, "classDirectory210")(
          identity
        ),
        mapBuildInfoKey(
          compilerBridge210 / Compile / resourceDirectories,
          "resourceDirectories210"
        )(
          identity
        ),
        mapBuildInfoKey(compilerBridge211 / scalaVersion, "scalaVersion211")(identity),
        mapBuildInfoKey(compilerBridge211 / scalaInstance, "scalaJars211")(_.allJars.toList),
        mapBuildInfoKey(compilerBridge211 / Compile / classDirectory, "classDirectory211")(
          identity
        ),
        mapBuildInfoKey(
          compilerBridge211 / Compile / resourceDirectories,
          "resourceDirectories211"
        )(
          identity
        ),
        mapBuildInfoKey(compilerBridge212 / scalaVersion, "scalaVersion212")(identity),
        mapBuildInfoKey(compilerBridge212 / scalaInstance, "scalaJars212")(_.allJars.toList),
        mapBuildInfoKey(compilerBridge212 / Compile / classDirectory, "classDirectory212")(
          identity
        ),
        mapBuildInfoKey(
          compilerBridge212 / Compile / resourceDirectories,
          "resourceDirectories212"
        )(
          identity
        ),
        mapBuildInfoKey(compilerBridge213 / scalaVersion, "scalaVersion213")(identity),
        mapBuildInfoKey(compilerBridge213 / scalaInstance, "scalaJars213")(_.allJars.toList),
        mapBuildInfoKey(compilerBridge213 / Compile / classDirectory, "classDirectory213")(
          identity
        ),
        mapBuildInfoKey(
          compilerBridge213 / Compile / resourceDirectories,
          "resourceDirectories213"
        )(
          identity
        ),
        mapBuildInfoKey(compilerBridgeScala213Bin / scalaVersion, "scalaVersion213Bin")(identity),
        mapBuildInfoKey(compilerBridgeScala213Bin / scalaInstance, "scalaJars213Bin")(
          _.allJars.toList
        ),
        mapBuildInfoKey(
          compilerBridgeScala213Bin / Compile / externalDependencyClasspath,
          "compilerBridge213Bin"
        )(bin => converter.toPath(bin.toList.head.data).toFile),
        mapBuildInfoKey(compilerBridgeScala3Bin / scalaVersion, "scalaVersion3Bin")(identity),
        mapBuildInfoKey(compilerBridgeScala3Bin / scalaInstance, "scalaJars3Bin")(_.allJars.toList),
        mapBuildInfoKey(
          compilerBridgeScala3Bin / Compile / externalDependencyClasspath,
          "compilerBridge3Bin"
        )(bin => converter.toPath(bin.toList.head.data).toFile),
        mapBuildInfoKey(
          compilerBridgeScala3Sources / scalaVersion,
          "bridgeSourceVersion"
        )(identity),
        mapBuildInfoKey(compilerBridgeScala3Sources / update, "bridgeSourceArtifacts")(
          _.matching(configurationFilter(Compile.name)).toList
        ),
        mapBuildInfoKey(compilerInterface.jvm(false) / Compile / packageBin, "compilerInterface")(
          converter.toPath(_).toFile
        ),
      )
    },
    Test / classLoaderLayeringStrategy := ClassLoaderLayeringStrategy.Flat,
    // so we have full access to com.sun.tools.javac on JDK 17
    Test / javaOptions ++= Seq(
      "--add-opens",
      "jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED",
      "--add-opens",
      "jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED",
    ),
    mimaSettings,
    mimaBinaryIssueFilters ++= Seq(
      exclude[DirectMissingMethodProblem]("sbt.internal.*"),
      exclude[IncompatibleSignatureProblem]("sbt.internal.*"),
      exclude[IncompatibleMethTypeProblem]("sbt.internal.*"),
      exclude[ReversedMissingMethodProblem]("sbt.internal.*"),
      exclude[MissingClassProblem]("sbt.internal.*"),
      exclude[IncompatibleResultTypeProblem]("sbt.internal.*"),
    )
  )
  .jvmPlatform(scalaVersions = scala3_only)
  .configure(addBaseSettingsAndTestDeps)

def resGenFile = (zincRootPath / "zinc" / "resGenerator").getAbsoluteFile

lazy val jar1 = (project in resGenFile / "jar1").settings(sampleProjectSettings("jar"))
lazy val jar2 = (project in resGenFile / "jar2").settings(sampleProjectSettings("jar"))
lazy val classesDep1 = (project in resGenFile / "classesDep1").settings(sampleProjectSettings(
  "zip"
))

lazy val zinc3 = zinc.jvm(scala3)

lazy val zincTesting = (projectMatrix in internalPath / "zinc-testing")
  .dependsOn(compilerInterface)
  .settings(
    name := "zinc Testing",
    baseSettings,
    publish / skip := true,
    libraryDependencies ++= Seq(hedgehog, sjsonnewScalaJson.value),
    dependencyOverrides += scalaXml,
  )
  .jvmPlatform(scalaVersions = scala3_only)
  .configure(addSbtIO, addSbtUtilLogging)

// Persists the incremental data structures
lazy val zincPersist = (projectMatrix in internalPath / "zinc-persist")
  .dependsOn(zincCore, zincCompileCore, zincCore % "test->test")
  .settings(
    name := "zinc Persist",
    libraryDependencies ++= List(
      sbinary,
      "org.scala-lang.modules" %% "scala-parallel-collections" % "1.3.0",
    ),
    compileOrder := sbt.CompileOrder.Mixed,
    Test / classLoaderLayeringStrategy := ClassLoaderLayeringStrategy.Flat,
    mimaSettings,
    mimaBinaryIssueFilters ++= ZincBuildUtil.excludeInternalProblems,
    mimaBinaryIssueFilters ++= Seq(
      exclude[IncompatibleMethTypeProblem]("xsbti.*"),
      exclude[ReversedMissingMethodProblem]("xsbti.*"),
      exclude[IncompatibleTemplateDefProblem]("sbt.internal.inc.schema.*"),
      exclude[MissingClassProblem]("xsbti.api.InternalApiProxy$"),
      exclude[MissingClassProblem]("xsbti.api.InternalApiProxy$Modifiers$"),
      exclude[MissingClassProblem]("xsbti.api.InternalApiProxy")
    ),
  )
  .jvmPlatform(scalaVersions = scala3_only)
  .configure(addBaseSettingsAndTestDeps)

// Implements the core functionality of detecting and propagating changes incrementally.
//   Defines the data structures for representing file fingerprints and relationships and the overall source analysis
lazy val zincCore = (projectMatrix in internalPath / "zinc-core")
  .dependsOn(
    zincCompileCore,
    zincApiInfo,
    zincClasspath,
    compilerInterface,
    // compilerBridge % Test,
    zincTesting % Test
  )
  .settings(
    // we need to fork because in unit tests we set usejavacp = true which means
    // we are expecting all of our dependencies to be on classpath so Scala compiler
    // can use them while constructing its own classpath for compilation
    Test / fork := true,
    // needed because we fork tests and tests are ran in parallel so we have multiple Scala
    // compiler instances that are memory hungry
    Test / javaOptions += "-Xmx1G",
    name := "zinc Core",
    compileOrder := sbt.CompileOrder.Mixed,
    mimaSettings,
    mimaBinaryIssueFilters ++= ZincBuildUtil.excludeInternalProblems,
    mimaBinaryIssueFilters ++= Seq(
      exclude[IncompatibleMethTypeProblem]("xsbti.*"),
      exclude[ReversedMissingMethodProblem]("xsbti.*"),
      exclude[MissingClassProblem]("xsbti.*"),
    ),
    libraryDependencies ++= List(
      "org.scala-lang.modules" %% "scala-parallel-collections" % "1.3.0"
    ),
  )
  .jvmPlatform(scalaVersions = scala3_only)
  .configure(addBaseSettingsAndTestDeps, addSbtIO, addSbtUtilLogging, addSbtUtilRelation)

lazy val zincBenchmarks = (projectMatrix in internalPath / "zinc-benchmarks")
  .dependsOn(zinc % "test->test", zincApiInfo % "test->test")
  .enablePlugins(JmhPlugin)
  .settings(
    publish / skip := true,
    baseSettings,
    name := "Benchmarks of Zinc and the compiler bridge",
    libraryDependencies ++= Seq(
      "org.eclipse.jgit" % "org.eclipse.jgit" % "7.8.1.202611041320-r",
      "net.openhft" % "affinity" % "2026.2",
    ),
    Test / javaOptions ++= List("-Xmx600M", "-Xms600M"),
    Test / run / mainClass := Some("xsbt.GlobalBenchmarkSetup"),
    inConfig(Jmh)(
      List(
        // Rewire as described at the bottom of https://github.com/ktoso/sbt-jmh#adding-to-your-project
        sourceDirectory := (Test / sourceDirectory).value,
        classDirectory := (Test / classDirectory).value,
        dependencyClasspath := (Test / dependencyClasspath).value,
        // rewire tasks, so that 'Jmh/run' automatically invokes 'Jmh/compile' (otherwise a clean 'Jmh/run' would fail)
        compile := Def.uncached(compile.dependsOn(Test / compile).value),
        run := run.dependsOn(Test / compile).evaluated,
      )
    ),
  )
  .jvmPlatform(scalaVersions = scala3_only)

// sbt-side interface to compiler.  Calls compiler-side interface reflectively
lazy val zincCompileCore = (projectMatrix in internalPath / "zinc-compile-core")
  .enablePlugins(ContrabandPlugin)
  .dependsOn(
    compilerInterface,
    zincClasspath,
    zincApiInfo,
    zincClassfile,
    zincTesting % Test
  )
  .settings(
    name := "zinc Compile Core",
    exportJars := false,
    libraryDependencies ++= Seq(
      // scalaCompiler.value % Test,
      launcherInterface,
      parserCombinator
    ),
    Test / unmanagedJars := Seq((compilerBridge212 / Compile / packageSrc).value).classpath,
    Compile / managedSourceDirectories += (Compile / generateContrabands / sourceManaged).value,
    Compile / generateContrabands / sourceManaged :=
      (internalPath / "zinc-compile-core" / "src" / "main" / "contraband-java")
        .getAbsoluteFile,
    mimaSettings,
    mimaBinaryIssueFilters ++= ZincBuildUtil.excludeInternalProblems,
  )
  .jvmPlatform(scalaVersions = scala3_only)
  .configure(addBaseSettingsAndTestDeps, addSbtUtilLogging, addSbtIO, addSbtUtilControl)

// defines Java structures used across Scala versions, such as the API structures and relationships extracted by
//   the analysis compiler phases and passed back to sbt.  The API structures are defined in a simple
//   format from which Java sources are generated by the sbt-contraband plugin.
lazy val compilerInterface = (projectMatrix in internalPath / "compiler-interface")
  .enablePlugins(ContrabandPlugin)
  .settings(
    baseSettings,
    name := "Compiler Interface",
    scalaVersion := scala3,
    exportJars := true,
    Compile / resourceGenerators += Def.task {
      val a = (Compile / compile).value
      generateVersionFile(version.value, (Compile / resourceManaged).value, streams.value, a)
    }.taskValue,
    Compile / generateContrabands / sourceManaged :=
      (internalPath / "compiler-interface" / "src" / "main" / "contraband-java").getAbsoluteFile,
    Compile / managedSourceDirectories += (Compile / generateContrabands / sourceManaged).value,
    crossPaths := false,
    autoScalaLibrary := false,
    mimaSettings,
    mimaBinaryIssueFilters ++= Seq(
      // 1.4.0 changed to VirtualFile. These should be internal to Zinc.
      exclude[ReversedMissingMethodProblem]("xsbti.AnalysisCallback.*"),
      exclude[Problem]("xsbti.compile.PerClasspathEntryLookup.*"),
      exclude[Problem]("xsbti.compile.ExternalHooks*"),
      exclude[Problem]("xsbti.compile.FileHash.*"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.Output.*"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.OutputGroup.*"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.SingleOutput.*"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.MultipleOutput.*"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.CachedCompiler.*"),
      exclude[Problem]("xsbti.compile.ClassFileManager.*"),
      exclude[Problem]("xsbti.compile.WrappedClassFileManager.*"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.DependencyChanges.*"),
      exclude[Problem]("xsbti.compile.ScalaCompiler.*"),
      exclude[Problem]("xsbti.compile.JavaTool.*"),
      exclude[Problem]("xsbti.compile.JavaTool.*"),
      exclude[Problem]("xsbti.compile.analysis.ReadSourceInfos.*"),
      exclude[Problem]("xsbti.compile.analysis.ReadStamps.*"),
      // This is a breaking change
      exclude[Problem]("xsbti.compile.CompileOptions.*"),
      exclude[Problem]("xsbti.compile.CompileProgress.*"),
      exclude[Problem]("xsbti.InteractiveConsoleFactory.createConsole"),
      // new API points
      exclude[DirectMissingMethodProblem]("xsbti.compile.IncrementalCompiler.compile"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.IncrementalCompiler.compile"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.ScalaInstance.loaderLibraryOnly"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.ScalaInstance.libraryJars"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.IncrementalCompiler.compileAllJava"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.ScalaInstance.loaderCompilerOnly"),
      exclude[ReversedMissingMethodProblem]("xsbti.compile.ScalaInstance.compilerJars"),
      exclude[InheritedNewAbstractMethodProblem]("xsbti.InteractiveConsoleInterface.close"),
    ),
  )
  .jvmPlatform(autoScalaLibrary = false)
  .configure(addSbtUtilInterface(_))

/**
 * Compiler-side interface to compiler that is compiled against the compiler being used either in advance or on the fly.
 * Includes API and Analyzer phases that extract source API and relationships.
 * As this is essentially implementations of the compiler-interface (per Scala compiler),
 * the code here should not be consumed without going through the classloader trick and the interface.
 * Due to the hermetic nature of the bridge, there's no necessity to keep binary compatibility across Zinc versions,
 * and therefore there's no `mimaSettings` added.
 * For the case of Scala 2.13 bridge, we didn't even have the bridge to compare against when Zinc 1.0.0 came out.
 */
lazy val compilerBridge = (projectMatrix in internalPath / "compiler-bridge")
  .dependsOn(compilerInterface)
  .settings(
    name := "Compiler Bridge",
    autoScalaLibrary := false,
    semanticdbEnabled := {
      semanticdbEnabled.value && !scalaVersion.value.startsWith("2.10")
    },
    baseSettings,
    // We need this for import Compat._
    Compile / scalacOptions --= Seq("-Ywarn-unused-import", "-Xfatal-warnings"),
    Compile / scalacOptions ++=
      (scalaVersion.value match
        case VersionNumber(Seq(2, 12, _*), _, _) =>
          List("-Ywarn-unused:-imports,-locals,-implicits,-explicits,-privates")
        case _ => Nil),
    libraryDependencies += scalaCompiler.value % "provided",
    exportJars := true,
    inBoth(unmanagedSourceDirectories ++= scalaPartialVersion.value.collect {
      case (2, y) if y == 10            => new File(scalaSource.value.getPath + "_2.10")
      case (2, y) if y == 11 || y == 12 => new File(scalaSource.value.getPath + "_2.11-12")
      case (2, y) if y >= 13            => new File(scalaSource.value.getPath + "_2.13")
    }.toList),
  )
  .defaultAxes(VirtualAxis.jvm)
  .jvmPlatform(scalaVersions = compilerBridgeVersions)

lazy val compilerBridge210 = compilerBridge.jvm(scala210)
lazy val compilerBridge211 = compilerBridge.jvm(scala211)
lazy val compilerBridge212 = compilerBridge.jvm(scala212)
lazy val compilerBridge213 = compilerBridge.jvm(scala213)
lazy val compilerBridgeScala213Bin = (project in internalPath / "compilerBridgeScala213Bin")
  .settings(
    name := "compilerBridgeScala213Bin",
    publish / skip := true,
    autoScalaLibrary := false,
    scalaVersion := scala213ForBridge,
    libraryDependencies += scala2BinaryBridge,
  )
lazy val compilerBridgeScala3Bin = (project in internalPath / "compilerBridgeScala3Bin")
  .settings(
    name := "compilerBridgeScala3Bin",
    publish / skip := true,
    autoScalaLibrary := false,
    scalaVersion := scala3ForBridge,
    libraryDependencies += scala3BinaryBridge,
  )
lazy val compilerBridgeScala3Sources = (project in internalPath / "compilerBridgeScala3Sources")
  .settings(
    publish / skip := true,
    autoScalaLibrary := false,
    scalaVersion := "3.10.1",
    libraryDependencies += ("org.scala-lang" % "scala3-sbt-bridge" % scalaVersion.value)
      .classifier("sources"),
  )

/**
 * Tests for the compiler bridge.
 * This is split into a separate subproject because testing introduces more dependencies
 * (Zinc API Info, which transitively depends on IO).
 */
lazy val compilerBridgeTest = (projectMatrix in internalPath / "compiler-bridge-test")
  .dependsOn(
    zinc3 % "compile->compile;test->test",
    compilerInterface.jvm(false)
  )
  .settings(
    name := "Compiler Bridge Test",
    baseSettings,
    bridgeTestDigests,
    scalaVersion := scala3,
    // we need to fork because in unit tests we set usejavacp = true which means
    // we are expecting all of our dependencies to be on classpath so Scala compiler
    // can use them while constructing its own classpath for compilation
    Test / fork := true,
    // needed because we fork tests and tests are ran in parallel so we have multiple Scala
    // compiler instances that are memory hungry
    Test / javaOptions += "-Xmx1G",
    Test / javaOptions += "-XX:ReservedCodeCacheSize=512M",
    Test / javaOptions += "-Dscalac.filebasedcache.defer.close.ms=0",
    Test / javaOptions += s"-Dzinc.build.compilerbridge.scalaVersion=${scala213}",
    publish / skip := true,
  )
  .jvmPlatform(scalaVersions = scala3_only)

val scalaPartialVersion = Def.setting(CrossVersion.partialVersion(scalaVersion.value))

def inBoth(ss: Setting[?]*): Seq[Setting[?]] = Seq(Compile, Test).flatMap(inConfig(_)(ss))

// defines operations on the API of a source, including determining whether it has changed and converting it to a string
//   and discovery of classes and annotations
lazy val zincApiInfo = (projectMatrix in internalPath / "zinc-apiinfo")
  .dependsOn(
    compilerInterface,
    // compilerBridge,
    zincClassfile % "compile;test->test"
  )
  .settings(
    name := "zinc ApiInfo",
    mimaSettings,
    mimaBinaryIssueFilters ++= Seq(
      exclude[IncompatibleMethTypeProblem]("xsbt.api.HashAPI.hashTypeParameters"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.HashAPI.hashAnnotations"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.HashAPI.hashParameters"),
      exclude[DirectMissingMethodProblem]("xsbt.api.HashAPI.hashDefinitionsWithExtraHashes"),
      exclude[DirectMissingMethodProblem]("xsbt.api.HashAPI.hashSeq"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.HashAPI.hashValueParameters"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.HashAPI.hashAnnotationArguments"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.HashAPI.hashTypes"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.Visit.visitTypeParameters"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.Visit.visitDefinitions"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.Visit.visitAnnotationArguments"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.Visit.visitAnnotations"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.Visit.visitValueParameters"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.Visit.visitParameters"),
      exclude[IncompatibleMethTypeProblem]("xsbt.api.Visit.visitTypes"),
      exclude[DirectMissingMethodProblem]("xsbt.api.HashAPI.apply"),
      exclude[DirectMissingMethodProblem]("xsbt.api.HashAPI.hashStructure0"),
      exclude[DirectMissingMethodProblem]("xsbt.api.HashAPI.hashStructure"),
      exclude[DirectMissingMethodProblem]("xsbt.api.HashAPI.hashDefinitions"),
      exclude[DirectMissingMethodProblem]("xsbt.api.HashAPI.this"),
      exclude[DirectMissingMethodProblem]("sbt.internal.inc.ClassToAPI.handleMalformedNameOf*"),
    ),
  )
  .jvmPlatform(scalaVersions = scala3_only)
  .configure(addBaseSettingsAndTestDeps(_))

// Utilities related to reflection, managing Scala versions, and custom class loaders
lazy val zincClasspath = (projectMatrix in internalPath / "zinc-classpath")
  .dependsOn(compilerInterface)
  .settings(
    name := "zinc Classpath",
    libraryDependencies ++= Seq(
      // scalaCompiler.value,
      launcherInterface
    ),
    mimaSettings,
    mimaBinaryIssueFilters ++= Seq(
      // private[sbt]
      exclude[DirectMissingMethodProblem](
        "sbt.internal.inc.classpath.ClasspathUtilities.printSource"
      ),
      exclude[DirectMissingMethodProblem](
        "sbt.internal.inc.classpath.ClasspathUtilities.compilerPlugins"
      ),
      exclude[DirectMissingMethodProblem]("sbt.internal.inc.classpath.ClasspathUtilities.asFile"),
      exclude[IncompatibleSignatureProblem]("sbt.internal.inc.classpath.ClasspathFilter.this"),
      exclude[IncompatibleResultTypeProblem](
        "sbt.internal.inc.classpath.NativeCopyConfig.*"
      ),
      exclude[IncompatibleResultTypeProblem](
        "sbt.internal.inc.ReflectUtilities.fields"
      ),
      exclude[IncompatibleSignatureProblem](
        "sbt.internal.inc.classpath.NativeCopyConfig.*"
      ),
      exclude[IncompatibleMethTypeProblem]("sbt.internal.inc.classpath.NativeCopyConfig.*"),
    ),
  )
  .jvmPlatform(scalaVersions = scala3_only)
  .configure(addBaseSettingsAndTestDeps, addSbtIO)

// class file reader and analyzer
lazy val zincClassfile = (projectMatrix in internalPath / "zinc-classfile")
  .dependsOn(compilerInterface, zincTesting % Test)
  .settings(
    name := "zinc Classfile",
    Compile / headerSources ~= { xs =>
      val excluded = Set("ZipCentralDir.java", "ZipConstants.java", "ZipUtils.java")
      xs filter { x =>
        !excluded(x.getName)
      }
    },
    mimaSettings,
    mimaBinaryIssueFilters ++= Seq(
      exclude[DirectMissingMethodProblem]("sbt.internal.inc.classfile.Analyze.apply"),
      // changes stemming from Scala 2.13 Seq changes
      exclude[IncompatibleResultTypeProblem]("sbt.internal.inc.IndexBasedZipFsOps.*"),
      exclude[IncompatibleMethTypeProblem]("sbt.internal.inc.IndexBasedZipFsOps.*"),
      exclude[IncompatibleMethTypeProblem]("sbt.internal.inc.CreateZip.*"),
      exclude[IncompatibleMethTypeProblem]("sbt.internal.inc.IndexBasedZipOps.*"),
      exclude[IncompatibleResultTypeProblem]("sbt.internal.inc.IndexBasedZipOps.*"),
      exclude[ReversedMissingMethodProblem]("sbt.internal.inc.IndexBasedZipOps.*"),
    ),
    mimaBinaryIssueFilters ++= ZincBuildUtil.excludeInternalProblems,
  )
  .jvmPlatform(scalaVersions = scala3_only)
  .configure(addBaseSettingsAndTestDeps, addSbtIO, addSbtUtilLogging)

// re-implementation of scripted engine
lazy val zincScripted = (projectMatrix in internalPath / "zinc-scripted")
  .dependsOn(zinc % "compile;test->test")
  .enablePlugins(BuildInfoPlugin)
  .settings(
    baseSettings,
    publish / skip := true,
    name := "zinc Scripted",
    Compile / buildInfo := Def.uncached(Nil), // Only generate build info for tests
    BuildInfoPlugin.buildInfoScopedSettings(Test),
    Test / buildInfoPackage := "sbt.internal.inc",
    Test / buildInfoKeys := Seq[BuildInfoKey]((zinc3 / sourceDirectory): SettingKey[File]),
    conflictWarning := ConflictWarning.disable,
  )
  .jvmPlatform(scalaVersions = scala3_only)
  .configure(addSbtUtilScripted)

lazy val zincScripted3 = zincScripted.jvm(scala3)

def bridges =
  if sys.props("java.specification.version") == "1.8" then
    List(compilerBridge210 / publishLocal, compilerBridge211 / publishLocal)
  else
    List(
      compilerBridge210 / publishLocal,
      compilerBridge211 / publishLocal,
      compilerBridge212 / publishLocal,
      compilerBridge213 / publishLocal,
    )

/**
 * Scripted tests load the compiler bridges built from this repository from their class directories,
 * so they need them compiled but not published.
 */
def scriptedBridges = List(
  compilerBridge210 / Compile / compile,
  compilerBridge211 / Compile / compile,
  compilerBridge212 / Compile / compile,
  compilerBridge213 / Compile / compile,
)

/**
 * These tests load the compiler bridges and pass options to the forked JVM, neither of which
 * sbt's incremental `test` sees as an input.
 */
def bridgeTestDigests = Def.settings(
  Test / extraTestDigests ++= Seq(
    Digest((compilerBridge210 / Compile / packageBin).value),
    Digest((compilerBridge211 / Compile / packageBin).value),
    Digest((compilerBridge212 / Compile / packageBin).value),
    Digest((compilerBridge213 / Compile / packageBin).value),
    Digest.sha256Hash((Test / javaOptions).value.mkString(" ").getBytes("UTF-8")),
  ),
)

val publishBridges = taskKey[Unit]("")
val crossTestBridges = taskKey[Unit]("")

addCommandAlias(
  "runBenchmarks", {
    val dir = IO.createTemporaryDirectory.getAbsolutePath
    val pattern = sys.props.getOrElse("benchmark.pattern", "")
    val jmhOptions = sys.props.getOrElse("benchmark.jmhOptions", "")
    Seq(
      s"${compilerBridge213.id}/packageBin",
      s"${compilerBridge212.id}/packageBin",
      s"${zincBenchmarks.jvm(scala3).id}/Test/run $dir $pattern",
      s"${zincBenchmarks.jvm(scala3).id}/Jmh/run -p _tempDir=$dir -prof gc -foe true $jmhOptions $pattern",
      s"""eval IO.delete(file("$dir"))""",
    ).mkString(";", ";", "")
  }
)

def scriptedTask: Def.Initialize[InputTask[Unit]] = Def.inputTask {
  val result = scriptedSource(dir => (_: State) => scriptedParser(dir)).parsed
  doScripted(
    (zincScripted3 / Test / fullClasspath).value.map(_.map(fileConverter.value.toPath(_).toFile)),
    (zincScripted3 / scalaInstance).value,
    scriptedSource.value,
    result,
    scriptedBufferLog.value,
    scriptedCompileToJar.value,
    scriptedParallelism.value,
  )
}.dependsOn(scriptedBridges*)
