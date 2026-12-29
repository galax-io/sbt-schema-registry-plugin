package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.Files

class SyncResolveSpec extends AnyFlatSpec with Matchers with EitherValues with TempFolder {

  import TestSchemas.schema

  private def sync(registry: Registry, subjects: RegistrySubject*): Either[SyncError, SyncReport] =
    Sync(subjects, folder, false, 1, "http://registry", registry)

  "Sync" should "read a root and its two references with one request each" in {
    val registry = InMemoryRegistry(Seq(schema("root", 1, "left" -> 1, "right" -> 2), schema("left", 1), schema("right", 2)))

    sync(registry, RegistrySubject.pinned("root", 1)).value

    registry.calls should contain theSameElementsAs Seq(
      RegistryCall.Version("root", 1),
      RegistryCall.Version("left", 1),
      RegistryCall.Version("right", 2),
    )
  }

  it should "read a schema that two paths reach once" in {
    val registry = InMemoryRegistry(
      Seq(schema("root", 1, "a" -> 1, "b" -> 1), schema("a", 1, "c" -> 1), schema("b", 1, "c" -> 1), schema("c", 1)),
    )

    val report = sync(registry, RegistrySubject.pinned("root", 1)).value

    registry.calls.count(_ == RegistryCall.Version("c", 1)) shouldBe 1
    report.files should have size 4
  }

  it should "stop at a cycle of references" in {
    val registry = InMemoryRegistry(Seq(schema("a", 1, "b" -> 1), schema("b", 1, "a" -> 1)))

    sync(registry, RegistrySubject.pinned("a", 1)).value

    registry.calls should have size 2
  }

  it should "read a latest version once, however the list and the references name it" in {
    val registry = InMemoryRegistry(Seq(schema("a", 1), schema("a", 2), schema("b", 1, "a" -> 2)))

    val report = sync(
      registry,
      RegistrySubject.latest("a"),
      RegistrySubject.pinned("a", 2),
      RegistrySubject.latest("a"),
      RegistrySubject.pinned("b", 1),
    ).value

    registry.calls should contain theSameElementsAs Seq(RegistryCall.Latest("a"), RegistryCall.Version("b", 1))
    report.files.map(_.getFileName.toString) should contain theSameElementsAs Seq("a-2.avsc", "b-1.avsc")
  }

  it should "write two pinned versions of one subject as two files" in {
    val registry = InMemoryRegistry(Seq(schema("a", 1), schema("a", 2)))

    sync(registry, RegistrySubject.pinned("a", 1), RegistrySubject.pinned("a", 2)).value

    fileNames shouldBe Seq(".schema-registry", "a-1.avsc", "a-2.avsc")
    Files.readString(folder.resolve("a-2.avsc")) shouldBe "body of a 2"
  }

  it should "take the subjects a pattern matches as a whole, reading the list of subjects once" in {
    val registry = InMemoryRegistry(
      Seq(schema("users-a", 1), schema("users-b", 1), schema("users-b", 2), schema("old-users-a", 1), schema("orders", 1)),
    )

    val report = sync(registry, RegistrySubject.matching("users-.*"), RegistrySubject.matching("users-b")).value

    registry.calls should contain theSameElementsAs
      Seq(RegistryCall.Subjects, RegistryCall.Latest("users-a"), RegistryCall.Latest("users-b"))
    report.files.map(_.getFileName.toString) should contain theSameElementsAs Seq("users-a-1.avsc", "users-b-2.avsc")
  }

  it should "not take a subject whose name only starts with a match" in {
    val registry = InMemoryRegistry(Seq(schema("users", 1), schema("users-value", 1)))

    sync(registry, RegistrySubject.matching("users")).value

    registry.calls should contain theSameElementsAs Seq(RegistryCall.Subjects, RegistryCall.Latest("users"))
  }

  it should "let an explicit entry override a pattern for the same subject" in {
    val registry = InMemoryRegistry(Seq(schema("users-a", 1), schema("users-a", 2), schema("users-b", 1)))

    val report = sync(registry, RegistrySubject.matching("users-.*"), RegistrySubject.pinned("users-a", 1)).value

    registry.calls should not contain RegistryCall.Latest("users-a")
    report.files.map(_.getFileName.toString) should contain theSameElementsAs Seq("users-a-1.avsc", "users-b-1.avsc")
  }

  it should "warn and ask the registry nothing when the list is empty" in {
    val registry = InMemoryRegistry(Seq(schema("a", 1)))

    val report = sync(registry).value

    registry.calls shouldBe empty
    report.warnings should have size 1
  }

  it should "warn about a pattern that matches no subject" in {
    val registry = InMemoryRegistry(Seq(schema("a", 1)))

    val report = sync(registry, RegistrySubject.matching("users-.*"), RegistrySubject.pinned("a", 1)).value

    report.warnings should have size 1
    report.warnings.mkString should include("users-.*")
  }

  it should "report the files of the roots and of the references sorted by name" in {
    val registry = InMemoryRegistry(Seq(schema("z", 1, "b" -> 1), schema("b", 1), schema("a", 1)))

    val report = sync(registry, RegistrySubject.pinned("z", 1), RegistrySubject.latest("a")).value

    report.files shouldBe Seq("a-1.avsc", "b-1.avsc", "z-1.avsc").map(folder.resolve)
  }
}
