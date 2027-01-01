package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class LevelsSpec extends AnyFlatSpec with Matchers with EitherValues {

  private val levels = Map("b" -> CompatibilityLevel.Full, "a" -> CompatibilityLevel.None)

  "Levels of a build" should "be written global first and then by the name of the subject" in {
    val registry = InMemoryRegistry(Seq.empty)

    val report = Levels.of(registry, Some(CompatibilityLevel.Backward), levels)

    registry.calls shouldBe Seq(
      RegistryCall.SetLevel(None, CompatibilityLevel.Backward),
      RegistryCall.SetLevel(Some("a"), CompatibilityLevel.None),
      RegistryCall.SetLevel(Some("b"), CompatibilityLevel.Full),
    )
    report.done shouldBe Seq(
      "global: compatibility level set to BACKWARD",
      "a: compatibility level set to NONE",
      "b: compatibility level set to FULL",
    )
    report.problems shouldBe empty
  }

  it should "say that there is nothing to write, and ask nothing, when none is set" in {
    val registry = InMemoryRegistry(Seq.empty)

    Levels.of(registry, None, Map.empty).warnings shouldBe
      Seq("no compatibility level is set in the build, so nothing is changed")
    registry.calls shouldBe empty
  }

  it should "go on after a refused one and name it" in {
    val refused  = RegistryCall.SetLevel(Some("a"), CompatibilityLevel.None)
    val registry = InMemoryRegistry(Seq.empty, failures = Map(refused -> RegistryError.Permanent("no right to")))

    val report = Levels.of(registry, None, levels)

    report.problems shouldBe Seq("a: no right to")
    report.done shouldBe Seq("b: compatibility level set to FULL")
  }

  it should "refuse a name that is none before anything is asked" in {
    val access = RegistryAccess(Seq("http://127.0.0.1:1"), 1.second, None, Map.empty, 0)

    Levels.run(access, None, levels.updated("a/b", CompatibilityLevel.Full)).left.value shouldBe "not a subject name: 'a/b'"
  }
}
