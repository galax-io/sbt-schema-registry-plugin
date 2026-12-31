package org.galaxio.schemaregistry

import org.openjdk.jmh.annotations.*

import java.util.concurrent.TimeUnit
import scala.compiletime.uninitialized

/** A registry in memory with this many subjects, each with three versions and a level of its own. */
final class SubjectsRegistry(size: Int) extends AdministeredRegistry {

  private val names = (0 until size).map(index => f"subject-$index%05d-value")
  private val held  = names.toSet

  def subjects(): Either[RegistryError, Seq[String]] = Right(names)

  def versions(subject: String, deleted: Boolean): Either[RegistryError, Seq[Int]] =
    Right(if (held(subject)) Seq(1, 2, 3) else Seq.empty)

  def level(subject: Option[String]): Either[RegistryError, Option[String]] = Right(Some("BACKWARD"))

  def version(subject: String, version: Int): Either[RegistryError, Schema] = unused

  def latest(subject: String): Either[RegistryError, Schema] = unused

  def setLevel(subject: Option[String], level: CompatibilityLevel): Either[RegistryError, Unit] = unused

  def delete(subject: String, version: Option[Int], permanent: Boolean): Either[RegistryError, Deleted] = unused

  def close(): Unit = ()

  private def unused: Either[RegistryError, Nothing] = Left(RegistryError.Permanent("the listing does not ask this"))
}

/** What the plugin does itself to list subjects: filtering, ordering, reading each of them and writing the lines. */
@BenchmarkMode(Array(Mode.AverageTime))
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
class SubjectListBenchmark {

  @Param(Array("50", "500"))
  var size: Int = uninitialized // scalafix:ok DisableSyntax.var

  private var registry: AdministeredRegistry = uninitialized // scalafix:ok DisableSyntax.var

  @Setup(Level.Trial)
  def fill(): Unit = {
    registry = SubjectsRegistry(size)
    val listed = list()
    if (listed.size != size + 1) sys.error(listed.headOption.getOrElse("nothing listed"))
  }

  @Benchmark
  def list(): Seq[String] =
    SubjectList.of(registry, Some("subject"), 4).fold(problem => sys.error(problem), _.lines)
}
