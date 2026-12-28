package org.galaxio.avro

import scala.annotation.tailrec

/** A schema fetched during reference resolution.
  *
  * Carries only what the graph walk needs: its concrete (resolved) version and the references it declares. Bodies are written
  * later by [[Downloader]].
  */
final case class ResolvedSchema(
    subject: String,
    version: Int,
    references: List[SchemaReference],
)

/** Pure, stack-safe transitive resolver for schema references.
  *
  * Given root subjects and an injected `fetch`, walks the reference graph breadth-first and returns every reachable schema as a
  * pinned subject (roots first, then transitive refs).
  *
  * Identity is `(subject, version)` (spec 007 clarification): the walk is cycle-safe and keeps divergent versions of the same
  * subject. The resolver performs no IO — `fetch` is the only effect, so it is fully testable with a `Map`-based stub.
  */
object ReferenceResolver {

  private type Request = (String, Option[Int])
  private type Answer  = Either[DownloadError, ResolvedSchema]

  /** @param roots
    *   requested subjects (Latest or Pinned)
    * @param fetch
    *   `(subject, Some(version)=pinned | None=latest) => resolved schema`. `fetch` MUST return a `ResolvedSchema` whose
    *   `subject` equals the requested subject — the dedup/visited keys and the emitted `Pinned` entries are derived from
    *   `resolved.subject`. It is not called again after it returned an error.
    * @return
    *   roots-first, deduped list of `RegistrySubject.Pinned`, or the first fetch error
    */
  def resolve(
      roots: List[RegistrySubject],
      fetch: (String, Option[Int]) => Either[DownloadError, ResolvedSchema],
  ): Either[DownloadError, List[RegistrySubject]] =
    resolveByLevel(roots, untilFirstError(fetch))

  /** The same walk as `resolve`, a level of the graph at a time, so that a caller can read a whole level at once.
    *
    * @param fetchLevel
    *   answers the requests in their order; it may stop after the first error
    */
  private[avro] def resolveByLevel(
      roots: List[RegistrySubject],
      fetchLevel: List[(String, Option[Int])] => List[Either[DownloadError, ResolvedSchema]],
  ): Either[DownloadError, List[RegistrySubject]] = {

    @tailrec
    def walk(level: List[Request], state: Walk): Either[DownloadError, List[RegistrySubject]] =
      if (level.isEmpty) Right(state.found.toList)
      else
        absorb(fetchLevel(level), state) match {
          case Left(error) => Left(error)
          case Right(next) => walk(next.discovered.toList, next.copy(discovered = Vector.empty))
        }

    val requested = roots.map {
      case RegistrySubject.Pinned(name, version) => (name, Some(version))
      case RegistrySubject.Latest(name)          => (name, None)
    }.distinct
    walk(requested, Walk(requested.toSet, Set.empty, Vector.empty, Vector.empty))
  }

  private def absorb(answers: List[Answer], state: Walk): Either[DownloadError, Walk] =
    answers.foldLeft(Right(state): Either[DownloadError, Walk]) { (walked, answer) =>
      for {
        current <- walked
        schema  <- answer
      } yield current.visit(schema)
    }

  private def untilFirstError(fetch: (String, Option[Int]) => Answer)(level: List[Request]): List[Answer] = {
    val (succeeded, rest) = level.iterator.map(fetch.tupled).span(_.isRight)
    succeeded.toList ++ rest.take(1).toList
  }

  /** State of the walk.
    *
    * @param requested
    *   everything asked for so far: nothing is asked for twice
    * @param visited
    *   the schemas found, by the version the registry returned: ends cycles and keeps a shared dependency single
    * @param found
    *   the result so far, in the order of the walk
    * @param discovered
    *   requests of the next level. Different versions of one subject are different requests
    */
  private final case class Walk(
      requested: Set[(String, Option[Int])],
      visited: Set[(String, Int)],
      found: Vector[RegistrySubject],
      discovered: Vector[(String, Option[Int])],
  ) {

    def visit(schema: ResolvedSchema): Walk = {
      val key = (schema.subject, schema.version)
      if (visited.contains(key)) this
      else {
        val children = schema.references
          .map(reference => (reference.subject, reference.version))
          .distinct
          .filterNot(visited.contains)
          .map { case (subject, version) => (subject, Option(version)) }
          .filterNot(requested.contains)
        Walk(
          requested ++ children,
          visited + key,
          found :+ RegistrySubject.Pinned(schema.subject, schema.version),
          discovered ++ children,
        )
      }
    }
  }
}
