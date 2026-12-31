package org.galaxio.schemaregistry

import org.galaxio.schemaregistry.confluent.ConfluentParser
import org.openjdk.jmh.annotations.*

import java.nio.file.{Files, Path}
import java.util.Comparator
import java.util.concurrent.TimeUnit
import scala.compiletime.uninitialized
import scala.util.Using

/** What the plugin does itself before it publishes linked schemas: reading and ordering the registrations, and parsing them.
  * The registrations form a tree written root first, every schema referring to up to ten others.
  */
@BenchmarkMode(Array(Mode.AverageTime))
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
class PublicationBenchmark {

  @Param(Array("50", "200"))
  var size: Int = uninitialized // scalafix:ok DisableSyntax.var

  private var folder: Path                           = uninitialized // scalafix:ok DisableSyntax.var
  private var registrations: Seq[SchemaRegistration] = uninitialized // scalafix:ok DisableSyntax.var
  private var planned: Seq[Planned]                  = uninitialized // scalafix:ok DisableSyntax.var

  private def ordered(): Seq[Planned] =
    PublicationPlan(registrations, false).fold(problems => sys.error(problems.mkString("\n")), identity)

  private def written(index: Int): SchemaRegistration = {
    val children = (index * 10 + 1 to index * 10 + 10).filter(_ < size)
    val fields   = children.map(child => s"""{"name":"r$child","type":"R$child"}""") :+ """{"name":"value","type":"string"}"""
    val body     = s"""{"type":"record","name":"R$index","fields":[${fields.mkString(",")}]}"""
    val file     = Files.writeString(folder.resolve(s"r$index.avsc"), body)
    SchemaRegistration(s"s$index", file.toFile, children.map(child => SchemaReference(s"R$child", s"s$child")))
  }

  @Setup(Level.Trial)
  def fill(): Unit = {
    folder = Files.createTempDirectory("benchmark-publication")
    registrations = (0 until size).map(written)
    planned = ordered()
    val report = parse()
    if (report.done.size != size) sys.error(report.problems.mkString("\n"))
  }

  @TearDown(Level.Trial)
  def remove(): Unit =
    Using.resource(Files.walk(folder))(_.sorted(Comparator.reverseOrder[Path]).forEach(Files.delete(_)))

  @Benchmark
  def plan(): Seq[Planned] = ordered()

  @Benchmark
  def parse(): PublicationReport = Validation(planned, TreeRegistry(0), ConfluentParser())
}
