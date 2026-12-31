package org.galaxio.schemaregistry

import org.openjdk.jmh.annotations.*

import java.nio.file.{Files, Path}
import java.util.Comparator
import java.util.concurrent.TimeUnit
import scala.compiletime.uninitialized
import scala.util.Using

/** A registry in memory holding a tree of schemas: every schema refers to up to ten others. */
final class TreeRegistry(size: Int) extends Registry {

  private val schemas: Map[String, Schema] = (0 until size).map { index =>
    val children = (index * 10 + 1 to index * 10 + 10).filter(_ < size)
    val body     = s"""{"type":"record","name":"R$index","fields":[{"name":"value","type":"string"}]}"""
    s"s$index" -> Schema(s"s$index", 1, SchemaKind.Avro, body, children.map(child => Reference(s"s$child", s"s$child", 1)))
  }.toMap

  private def read(subject: String): Either[RegistryError, Schema] =
    schemas.get(subject).toRight(RegistryError.Permanent(subject))

  def version(subject: String, version: Int): Either[RegistryError, Schema] = read(subject)

  def latest(subject: String): Either[RegistryError, Schema] = read(subject)

  def subjects(): Either[RegistryError, Seq[String]] = Right(schemas.keys.toSeq)

  def close(): Unit = ()
}

/** What the plugin does itself for a graph of schemas, without the network: the first download into an empty folder and a
  * repeat that finds everything unchanged.
  */
@BenchmarkMode(Array(Mode.AverageTime))
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
class SyncBenchmark {

  @Param(Array("10", "100", "1000"))
  var size: Int = uninitialized // scalafix:ok DisableSyntax.var

  private var registry: TreeRegistry = uninitialized // scalafix:ok DisableSyntax.var
  private var filled: Path           = uninitialized // scalafix:ok DisableSyntax.var
  private var empty: Path            = uninitialized // scalafix:ok DisableSyntax.var

  private val root = Seq(RegistrySubject.latest("s0"))

  private def sync(folder: Path): SyncReport =
    Sync(root, folder, false, 4, "benchmark", registry).fold(error => sys.error(error.message), identity)

  private def delete(folder: Path): Unit =
    Using.resource(Files.walk(folder))(_.sorted(Comparator.reverseOrder[Path]).forEach(Files.delete(_)))

  @Setup(Level.Trial)
  def fill(): Unit = {
    registry = TreeRegistry(size)
    filled = Files.createTempDirectory("benchmark-filled")
    val _ = sync(filled)
  }

  @Setup(Level.Invocation)
  def clear(): Unit = empty = Files.createTempDirectory("benchmark-empty")

  @TearDown(Level.Invocation)
  def drop(): Unit = delete(empty)

  @TearDown(Level.Trial)
  def remove(): Unit = delete(filled)

  @Benchmark
  def firstDownload(): SyncReport = sync(empty)

  @Benchmark
  def repeatUnchanged(): SyncReport = sync(filled)
}
