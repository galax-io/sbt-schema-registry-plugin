package org.galaxio.schemaregistry

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.Files

class ManifestSpec extends AnyFlatSpec with Matchers with TempFolder {

  private val entries = Seq(
    ManifestEntry(
      registry = "http://a:8081,http://b:8081",
      file = "orders value-3.avsc",
      subject = "orders value",
      version = 3,
      kind = SchemaKind.Avro,
      sha256 = "ab12",
      owned = true,
      references = Seq(SubjectVersion("customer", 1), SubjectVersion("item", 2)),
    ),
    ManifestEntry("http://a:8081 cluster-1", "users-1.proto", "users", 1, SchemaKind.Protobuf, "cd34", owned = false, Seq.empty),
  )

  "The manifest" should "read back what was written" in {
    Manifest.write(folder, entries)
    Manifest.read(folder) shouldBe ManifestContent(entries, Seq.empty)
    fileNames shouldBe Seq(Manifest.FileName)
  }

  it should "hold nothing and warn of nothing when there is no file" in {
    Manifest.read(folder) shouldBe ManifestContent(Seq.empty, Seq.empty)
  }

  it should "hold nothing and warn for another format version" in {
    write(Manifest.FileName, "schema-registry\t2\n")
    Manifest.read(folder).entries shouldBe empty
    Manifest.read(folder).warnings should have size 1
  }

  it should "hold nothing and warn for a file it cannot parse" in {
    val broken = Seq(
      "",
      "plain text",
      "schema-registry\t1\nfile\tr\tf\ts\tnot-a-number\tavsc\tsha\ttrue",
      "schema-registry\t1\nfile\tr\tf\ts\t1\ttxt\tsha\ttrue",
      "schema-registry\t1\nfile\tr\tf\ts\t1\tavsc\tsha\tmaybe",
      "schema-registry\t1\nfile\tr\tf\ts\t1\tavsc\tsha\ttrue\tdangling-reference",
      "schema-registry\t1\nfile\ttoo\tshort",
    )
    broken.foreach { content =>
      write(Manifest.FileName, content)
      withClue(content)(Manifest.read(folder).entries shouldBe empty)
      withClue(content)(Manifest.read(folder).warnings should have size 1)
    }
  }

  it should "hold nothing and warn for bytes that are not text" in {
    Files.write(folder.resolve(Manifest.FileName), Array[Byte](-1, -2, -3))
    Manifest.read(folder).entries shouldBe empty
    Manifest.read(folder).warnings should have size 1
  }
}
