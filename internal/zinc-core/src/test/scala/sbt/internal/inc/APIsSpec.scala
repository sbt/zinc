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

class APIsSpec extends UnitSpec {
  private val apis =
    APIs.empty
      .markExternalAPI("kept", APIs.emptyAnalyzedClass)
      .markExternalAPI("dropped", APIs.emptyAnalyzedClass)

  "filterExt" should "only keep the matching external APIs" in {
    assert(apis.filterExt(_ == "kept").allExternals == Set("kept"))
  }

  // A lazy result retains the predicate, and through it the relations of the previous analysis
  it should "not evaluate the predicate after returning" in {
    var calls = 0
    val filtered = apis.filterExt { name => calls += 1; name == "kept" }
    val callsWhenReturned = calls
    filtered.externalAPI("kept")
    filtered.allExternals.toList
    assert(calls == callsWhenReturned)
  }
}
