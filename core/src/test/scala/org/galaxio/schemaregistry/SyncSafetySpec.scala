package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.channels.ServerSocketChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.attribute.FileTime
import java.nio.file.{Files, Paths}
import scala.util.Using

class SyncSafetySpec extends AnyFlatSpec with Matchers with EitherValues with TempFolder {

  import TestSchemas.schema

  private val rootAndLeaf = Seq(schema("root", 1, "leaf" -> 1), schema("leaf", 1))

  private def download(registry: Registry, subjects: RegistrySubject*): Either[SyncError, SyncReport] =
    Sync(subjects, folder, false, 1, "http://registry", registry)

  private def cleaning(registry: Registry, subjects: RegistrySubject*): Either[SyncError, SyncReport] =
    Sync(subjects, folder, true, 1, "http://registry", registry)

  "A download" should "refuse a subject name that cannot name a file, wherever the name comes from" in {
    val referred = InMemoryRegistry(Seq(schema("a", 1, "../b" -> 1), schema("../b", 1)))
    val listed   = InMemoryRegistry(Seq(schema("x/y", 1)))

    download(referred, RegistrySubject.pinned("a", 1)).left.value.message should include("../b")
    download(listed, RegistrySubject.matching("x.*")).left.value.message should include("x/y")
    fileNames shouldBe empty
  }

  it should "refuse a subject name that cannot be a path, and write nothing" in {
    val name = "orders\ud800"

    val answer = download(InMemoryRegistry(Seq(schema(name, 1))), RegistrySubject.pinned(name, 1))

    answer.left.value.message should include(folder.toString)
    fileNames shouldBe empty
  }

  it should "not ask the registry for a name that is a step of a path" in {
    val referred = InMemoryRegistry(Seq(schema("a", 1, ".." -> 1), schema("..", 1)))
    val listed   = InMemoryRegistry(Seq(schema("..", 1)))

    download(referred, RegistrySubject.pinned("a", 1)).left.value.message should include("'..'")
    download(listed, RegistrySubject.matching(".*")).left.value.message should include("'..'")
    referred.calls shouldBe Seq(RegistryCall.Version("a", 1))
    listed.calls shouldBe Seq(RegistryCall.Subjects)
    fileNames shouldBe empty
  }

  it should "record a schema under the encoded name of its file and not read it again" in {
    val registry = InMemoryRegistry(Seq(schema("a:b", 1)))

    val first  = download(registry, RegistrySubject.pinned("a:b", 1)).value
    val second = download(registry, RegistrySubject.pinned("a:b", 1)).value

    Seq(first, second).map(_.files) shouldBe Seq.fill(2)(Seq(folder.resolve("a%x3Ab-1.avsc")))
    registry.calls shouldBe Seq(RegistryCall.Version("a:b", 1))
    second.warnings shouldBe empty
    fileNames shouldBe Seq(".schema-registry", "a%x3Ab-1.avsc")
  }

  it should "name a file after the subject it asked for, whatever name the answer holds" in {
    val outside = s"../outside-${folder.getFileName}"
    val held    = InMemoryRegistry(Seq(schema("orders", 1), schema("users", 1)))
    val lying   = new Registry {
      def version(subject: String, version: Int): Either[RegistryError, Schema] =
        held.version(subject, version).map(_.copy(subject = outside))
      def latest(subject: String): Either[RegistryError, Schema]                = held.latest(subject).map(_.copy(subject = outside))
      def subjects(): Either[RegistryError, Seq[String]]                        = held.subjects()
      def close(): Unit                                                         = ()
    }

    val files   = Seq(RegistrySubject.latest("orders"), RegistrySubject.pinned("users", 1))
      .map(wanted => download(lying, wanted).value.files)
    val escaped = Files.deleteIfExists(folder.resolve(s"$outside-1.avsc").normalize)

    escaped shouldBe false
    files shouldBe Seq("orders-1.avsc", "users-1.avsc").map(name => Seq(folder.resolve(name)))
    fileNames shouldBe Seq(".schema-registry", "orders-1.avsc", "users-1.avsc")
  }

  it should "refuse file names that differ only in the case or in the form of a letter" in {
    val cased    = InMemoryRegistry(Seq(schema("Orders", 1), schema("orders", 1)))
    val composed = InMemoryRegistry(Seq(schema("caf\u00e9", 1), schema("cafe\u0301", 1)))

    download(cased, RegistrySubject.pinned("Orders", 1), RegistrySubject.pinned("orders", 1)).left.value.message should
      include("orders-1.avsc")
    download(
      composed,
      RegistrySubject.pinned("caf\u00e9", 1),
      RegistrySubject.pinned("cafe\u0301", 1),
    ).left.value.message should
      include("-1.avsc")
    fileNames shouldBe empty

    write("USERS-1.avsc", "mine")

    download(InMemoryRegistry(Seq(schema("users", 1))), RegistrySubject.pinned("users", 1)).left.value.message should
      include("USERS-1.avsc")
    fileNames shouldBe Seq("USERS-1.avsc")
  }

  it should "write nothing and leave a file it did not write when its content differs" in {
    write("leaf-1.avsc", "mine")

    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1)).left.value.message should include("leaf-1.avsc")

    fileNames shouldBe Seq("leaf-1.avsc")
    Files.readString(folder.resolve("leaf-1.avsc")) shouldBe "mine"
  }

  it should "keep the files it no longer needs as its own until a download with cleanup removes them" in {
    val other = Seq(schema("other", 1))
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1)).value

    download(InMemoryRegistry(other), RegistrySubject.pinned("other", 1)).value

    fileNames should contain allOf ("leaf-1.avsc", "other-1.avsc", "root-1.avsc")

    cleaning(InMemoryRegistry(other), RegistrySubject.pinned("other", 1)).value

    fileNames shouldBe Seq(".schema-registry", "other-1.avsc")
  }

  it should "keep an unused file that was changed by hand, warn about it and still count it as its own" in {
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1)).value
    write("root-1.avsc", "edited")

    val report = cleaning(InMemoryRegistry(Seq(schema("other", 1))), RegistrySubject.pinned("other", 1)).value

    fileNames shouldBe Seq(".schema-registry", "other-1.avsc", "root-1.avsc")
    Files.readString(folder.resolve("root-1.avsc")) shouldBe "edited"
    report.warnings.mkString should include("root-1.avsc")
    Manifest.read(folder).entries.filter(_.owned).map(_.file) should contain("root-1.avsc")
  }

  it should "use a file that already holds the schema without writing it, and never remove it" in {
    val leaf = write("leaf-1.avsc", "body of leaf 1")
    Files.setLastModifiedTime(leaf, FileTime.fromMillis(0))

    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1)).value
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1)).value

    Files.getLastModifiedTime(leaf).toMillis shouldBe 0

    cleaning(InMemoryRegistry(Seq(schema("other", 1))), RegistrySubject.pinned("other", 1)).value

    fileNames shouldBe Seq(".schema-registry", "leaf-1.avsc", "other-1.avsc")
  }

  it should "refuse a symbolic link or a directory where a schema file belongs" in {
    val target = write("elsewhere.txt", "body of leaf 1")
    val link   = Files.createSymbolicLink(folder.resolve("leaf-1.avsc"), target)

    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1)).left.value.message should include("leaf-1.avsc")

    Files.delete(link)
    Files.createDirectory(folder.resolve("leaf-1.avsc"))

    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1)).left.value.message should include("leaf-1.avsc")
    fileNames shouldBe Seq("elsewhere.txt", "leaf-1.avsc")
    Files.readString(target) shouldBe "body of leaf 1"
  }

  it should "not remove a link that was put in the place of an unused file" in {
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1)).value
    val target = write("elsewhere.txt", "body of leaf 1")
    Files.delete(folder.resolve("leaf-1.avsc"))
    Files.createSymbolicLink(folder.resolve("leaf-1.avsc"), target)

    cleaning(InMemoryRegistry(Seq(schema("other", 1))), RegistrySubject.pinned("other", 1)).value

    fileNames should contain("leaf-1.avsc")
  }

  it should "ignore a record of the manifest that does not name a file of the folder" in {
    val outside = Files.createTempFile(folder.getParent, "outside", ".avsc")
    Files.writeString(outside, "keep")
    val record  = s"../${outside.getFileName}"
    val entry   =
      ManifestEntry(
        "http://registry",
        record,
        "gone",
        1,
        SchemaKind.Avro,
        SchemaFiles.sha256("keep".getBytes(UTF_8)),
        true,
        Seq.empty,
      )
    Manifest.write(folder, Seq(entry))

    val report = cleaning(InMemoryRegistry(Seq(schema("other", 1))), RegistrySubject.pinned("other", 1)).value

    val kept = Files.deleteIfExists(outside)
    kept shouldBe true
    report.warnings.mkString should include(record)
  }

  it should "ignore a record of the manifest that names another file of the folder" in {
    write("notes.txt", "keep")
    val entry = ManifestEntry(
      "http://registry",
      "notes.txt",
      "gone",
      1,
      SchemaKind.Avro,
      SchemaFiles.sha256("keep".getBytes(UTF_8)),
      true,
      Seq.empty,
    )
    Manifest.write(folder, Seq(entry))

    val report = cleaning(InMemoryRegistry(Seq(schema("other", 1))), RegistrySubject.pinned("other", 1)).value

    fileNames should contain("notes.txt")
    report.warnings.mkString should include("notes.txt")
  }

  it should "keep every earlier file, a file that is no longer needed too, when a new one cannot be written" in {
    val long = "z" * 300
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.pinned("root", 1)).value

    val answer = cleaning(
      InMemoryRegistry(rootAndLeaf :+ schema(long, 1)),
      RegistrySubject.pinned("leaf", 1),
      RegistrySubject.pinned(long, 1),
    )

    answer.left.value.message should include(folder.toString)
    fileNames should contain allOf ("leaf-1.avsc", "root-1.avsc")
    Files.readString(folder.resolve("root-1.avsc")) shouldBe "body of root 1"
    Files.readString(folder.resolve("leaf-1.avsc")) shouldBe "body of leaf 1"
  }

  it should "ignore a record of the manifest whose subject name leads outside the folder" in {
    val outside = s"../gone-${folder.getFileName}"
    val file    = folder.resolve(s"$outside-1.avsc").normalize
    Files.writeString(file, "keep")
    val entry   = ManifestEntry(
      "http://registry",
      s"$outside-1.avsc",
      outside,
      1,
      SchemaKind.Avro,
      SchemaFiles.sha256("keep".getBytes(UTF_8)),
      true,
      Seq.empty,
    )
    Manifest.write(folder, Seq(entry))

    cleaning(InMemoryRegistry(Seq(schema("other", 1))), RegistrySubject.pinned("other", 1)).value

    Files.deleteIfExists(file) shouldBe true
  }

  it should "leave the folder as it was when the registry fails on any schema" in {
    download(InMemoryRegistry(rootAndLeaf), RegistrySubject.latest("root")).value
    def snapshot = fileNames.map(name => name -> Files.readString(folder.resolve(name)))
    val before   = snapshot
    val newer    = InMemoryRegistry(
      Seq(schema("root", 2, "other" -> 1), schema("other", 1)) ++ rootAndLeaf,
      Map(RegistryCall.Version("other", 1) -> RegistryError.Transient("down")),
    )

    download(newer, RegistrySubject.latest("root")).left.value shouldBe SyncError("down")

    snapshot shouldBe before
  }

  it should "answer with an error, not an exception, when the folder cannot be written" in {
    val taken = write("taken", "a file where the folder belongs")

    val answer =
      Sync(Seq(RegistrySubject.pinned("leaf", 1)), taken, false, 1, "http://registry", InMemoryRegistry(rootAndLeaf))

    answer.left.value.message should include(taken.toString)
  }

  "A file name" should "be refused when it is not the whole name of a file directly in the folder" in {
    SchemaFiles.inside(folder, Seq("orders-1.avsc", ":.ctx:orders-1.avsc")) shouldBe Right(())
    Seq(
      "../orders-1.avsc",
      "a/orders-1.avsc",
      "/tmp/orders-1.avsc",
      "orders\u0000-1.avsc",
      "./orders-1.avsc",
      "a/../orders-1.avsc",
      "orders-1.avsc/",
    ).foreach { name =>
      SchemaFiles.inside(folder, Seq(name)).left.value.message should include(folder.toString)
    }
  }

  it should "be accepted in a folder that is written from the current one" in {
    Seq(".", "", "a/..").foreach { written =>
      SchemaFiles.inside(Paths.get(written), Seq("orders-1.avsc")) shouldBe Right(())
    }
  }

  "A file that cannot be read" should "end the download with an error, not an exception" in {
    val short = Files.createTempDirectory(Paths.get("/tmp"), "s")
    val file  = short.resolve("leaf-1.avsc")
    try
      Using.resource(ServerSocketChannel.open(StandardProtocolFamily.UNIX)) { socket =>
        socket.bind(UnixDomainSocketAddress.of(file))

        val registry = InMemoryRegistry(rootAndLeaf)
        val answer   = Sync(Seq(RegistrySubject.pinned("root", 1)), short, false, 1, "http://registry", registry)

        answer.left.value.message should include(short.toString)
      }
    finally {
      Files.deleteIfExists(file)
      Files.delete(short)
    }
  }
}
