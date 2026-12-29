package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.Files
import java.nio.file.attribute.FileTime

class SyncCacheSpec extends AnyFlatSpec with Matchers with EitherValues with TempFolder {

  import TestSchemas.schema

  private val rootAndLeaf = Seq(schema("root", 1, "leaf" -> 1), schema("leaf", 1))

  private def download(registry: Registry, subjects: RegistrySubject*): SyncReport =
    Sync(subjects, folder, false, 1, "http://registry", registry).value

  "A repeated download" should "read neither a pinned version nor its references again" in {
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1))
    val registry = InMemoryRegistry(rootAndLeaf)

    val report = download(registry, RegistrySubject.pinned("root", 1))

    registry.calls shouldBe empty
    report.files shouldBe Seq("leaf-1.avsc", "root-1.avsc").map(folder.resolve)
  }

  it should "leave a file that already holds the latest schema as it is" in {
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.latest("root"))
    Seq("leaf-1.avsc", "root-1.avsc").foreach(name => Files.setLastModifiedTime(folder.resolve(name), FileTime.fromMillis(0)))

    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.latest("root"))

    Files.getLastModifiedTime(folder.resolve("root-1.avsc")).toMillis shouldBe 0
    Files.getLastModifiedTime(folder.resolve("leaf-1.avsc")).toMillis shouldBe 0
  }

  it should "read a changed and a deleted file again and put both back" in {
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1))
    write("root-1.avsc", "edited")
    Files.delete(folder.resolve("leaf-1.avsc"))
    val registry = InMemoryRegistry(rootAndLeaf)

    download(registry, RegistrySubject.pinned("root", 1))

    registry.calls should contain theSameElementsAs Seq(RegistryCall.Version("root", 1), RegistryCall.Version("leaf", 1))
    Files.readString(folder.resolve("root-1.avsc")) shouldBe "body of root 1"
    Files.readString(folder.resolve("leaf-1.avsc")) shouldBe "body of leaf 1"
  }

  it should "read again each file another registry put in the folder" in {
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1))
    Manifest.write(
      folder,
      Manifest.read(folder).entries.map(entry => if (entry.subject == "leaf") entry.copy(registry = "http://other") else entry),
    )
    val registry = InMemoryRegistry(rootAndLeaf)

    download(registry, RegistrySubject.pinned("root", 1))

    registry.calls shouldBe Seq(RegistryCall.Version("leaf", 1))
  }

  it should "read only the latest version again and take its references from the folder" in {
    val chain    = Seq(schema("root", 1, "mid" -> 1), schema("mid", 1, "leaf" -> 1), schema("leaf", 1))
    download(InMemoryRegistry(chain), RegistrySubject.latest("root"))
    val registry = InMemoryRegistry(chain)

    val report = download(registry, RegistrySubject.latest("root"))

    registry.calls shouldBe Seq(RegistryCall.Latest("root"))
    report.files should have size 3
  }

  it should "fail a pattern when the registry does not answer instead of taking the names from the folder" in {
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.matching("root"))
    val registry = InMemoryRegistry(rootAndLeaf, Map(RegistryCall.Subjects -> RegistryError.Transient("down")))

    val result = Sync(Seq(RegistrySubject.matching("root")), folder, false, 1, "http://registry", registry)

    result.left.value shouldBe SyncError("down")
  }

  it should "read the list of subjects once and one latest version for every name of a pattern" in {
    val schemas  = Seq(schema("users-a", 1), schema("users-b", 1, "leaf" -> 1), schema("leaf", 1))
    download(InMemoryRegistry(schemas), RegistrySubject.matching("users-.*"))
    val registry = InMemoryRegistry(schemas)

    download(registry, RegistrySubject.matching("users-.*"))

    registry.calls should contain theSameElementsAs
      Seq(RegistryCall.Subjects, RegistryCall.Latest("users-a"), RegistryCall.Latest("users-b"))
  }

  it should "stop at a cycle of references the folder remembers" in {
    val cycle    = Seq(schema("a", 1, "b" -> 1), schema("b", 1, "a" -> 1))
    download(InMemoryRegistry(cycle), RegistrySubject.pinned("a", 1))
    val registry = InMemoryRegistry(cycle)

    val report = download(registry, RegistrySubject.pinned("a", 1))

    registry.calls shouldBe empty
    report.files should have size 2
  }
}
