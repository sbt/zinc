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

import xsbti.VirtualFileRef
import xsbti.api.{ DependencyContext, InternalDependency }
import xsbti.api.DependencyContext.{ DependencyByInheritance, DependencyByMemberRef }

class BridgingClassesSpec extends UnitSpec {
  private val src = VirtualFileRef.of("Src.scala")

  private def relations(deps: (String, String, DependencyContext)*): Relations =
    Relations.empty.addInternalSrcDeps(
      src,
      deps.map { case (from, to, ctx) => InternalDependency.of(from, to, ctx) }
    )

  private def bridging(rel: Relations, invalidated: String*): Set[String] =
    IncrementalCommon.bridgingClasses(rel, invalidated.toSet)

  it should "ignore paths through two unchanged classes" in {
    val rel = relations(
      ("Z", "Y2", DependencyByMemberRef),
      ("Y2", "Y1", DependencyByMemberRef),
      ("Y1", "X", DependencyByMemberRef),
    )
    assert(bridging(rel, "Z", "X") == Set.empty)
  }

  it should "return nothing when no path leads back to a changed class" in {
    val rel = relations(
      ("Dependent", "X", DependencyByMemberRef),
      ("X", "Upstream", DependencyByMemberRef),
    )
    assert(bridging(rel, "X") == Set.empty)
    assert(bridging(rel) == Set.empty)
  }

  it should "follow inheritance edges" in {
    val rel = relations(
      ("B", "A", DependencyByInheritance),
      ("Test", "B", DependencyByMemberRef),
    )
    assert(bridging(rel, "A", "Test") == Set("B"))
  }
}
