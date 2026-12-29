package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.{CyclicBarrier, TimeUnit}
import scala.util.Try

class SyncParallelSpec extends AnyFlatSpec with Matchers with EitherValues with TempFolder {

  private val names    = Seq("a", "b", "c", "d", "e", "f")
  private val subjects = names.map(RegistrySubject.latest)

  private def readingLatest(read: String => Either[RegistryError, Schema]): Registry =
    new Registry {
      def version(subject: String, version: Int): Either[RegistryError, Schema] = read(subject)
      def latest(subject: String): Either[RegistryError, Schema]                = read(subject)
      def subjects(): Either[RegistryError, Seq[String]]                        = Right(names)
      def close(): Unit                                                         = ()
    }

  "Reads" should "go on at the same time, never more of them than the parallelism" in {
    val together = CyclicBarrier(3)
    val running  = AtomicInteger()
    val most     = AtomicInteger()
    val registry = readingLatest { subject =>
      most.accumulateAndGet(running.incrementAndGet(), math.max)
      val met = Try(together.await(5, TimeUnit.SECONDS))
      running.decrementAndGet()
      met.toEither.left.map(_ => RegistryError.Permanent("read alone")).map(_ => TestSchemas.schema(subject, 1))
    }

    val report = Sync(subjects, folder, false, 3, "http://registry", registry).value

    most.get shouldBe 3
    report.files.map(_.getFileName.toString) shouldBe names.map(name => s"$name-1.avsc")
  }

  "A failed read" should "be reported, and no new read started after it" in {
    val started  = AtomicInteger()
    val registry = readingLatest { _ =>
      Left(RegistryError.Permanent(s"read ${started.incrementAndGet()} failed"))
    }

    Sync(subjects, folder, false, 1, "http://registry", registry).left.value.message shouldBe "read 1 failed"

    started.get shouldBe 1
    fileNames shouldBe empty
  }
}
