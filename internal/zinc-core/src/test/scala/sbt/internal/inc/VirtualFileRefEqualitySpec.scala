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

import hedgehog.Result
import hedgehog.runner.*
import xsbti.{ HashedVirtualFileRef, VirtualFileRef }

object VirtualFileRefEqualitySpec extends Properties:
  private val id = "output/a.txt"
  private val plain = VirtualFileRef.of(id)
  private val hashed = HashedVirtualFileRef.of(id, "sha256-abc", 3L)

  override def tests: List[Test] = List(
    example("plain and mapped refs compare by ID and are unequal to hashed refs", mixedRefs),
    example("hashed refs compare by ID, content hash, and size", hashedRefs),
    example("mixed ref lookups agree before and after the switch to HashSet", setLookups),
  )

  private def mixedRefs: Result =
    val mapped = MappedVirtualFile(id, Map.empty)
    assert(plain.equals(mapped))
    assert(mapped.equals(plain))
    assert(plain.hashCode() == mapped.hashCode())
    assert(!plain.equals(hashed))
    assert(!hashed.equals(plain))
    assert(!mapped.equals(hashed))
    assert(!hashed.equals(mapped))
    Result.success

  private def hashedRefs: Result =
    val same = HashedVirtualFileRef.of(id, "sha256-abc", 3L)
    assert(hashed.equals(same))
    assert(hashed.hashCode() == same.hashCode())
    assert(!hashed.equals(HashedVirtualFileRef.of("output/b.txt", "sha256-abc", 3L)))
    assert(!hashed.equals(HashedVirtualFileRef.of(id, "sha256-def", 3L)))
    assert(!hashed.equals(HashedVirtualFileRef.of(id, "sha256-abc", 4L)))
    Result.success

  private def setLookups: Result =
    val others = (1 to 4).map(n => HashedVirtualFileRef.of(s"output/$n.txt", "sha256-def", 3L))
    val four = Set.from[VirtualFileRef](hashed +: others.take(3))
    val five = four + others.last
    assert(!four.contains(plain))
    assert(!five.contains(plain))
    Result.success
end VirtualFileRefEqualitySpec
