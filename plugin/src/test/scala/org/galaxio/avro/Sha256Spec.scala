package org.galaxio.avro

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.{Files, Path}
import scala.util.Using

class Sha256Spec extends AnyFlatSpec with Matchers {

  private def withTempDir(test: Path => Any): Unit = {
    val dir = Files.createTempDirectory("sha256-test")
    try test(dir)
    finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists)
  }

  "Sha256.ofBytes" should "hash the empty array to the known SHA-256 vector" in {
    Sha256.ofBytes(Array.emptyByteArray) shouldBe "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
  }

  it should "hash 'abc' to the known SHA-256 vector" in {
    Sha256.ofBytes("abc".getBytes(StandardCharsets.UTF_8)) shouldBe
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
  }

  it should "always give 64 lowercase hex characters" in {
    Sha256.ofBytes(Array.fill(1000)(0xff.toByte)) should fullyMatch regex "[0-9a-f]{64}"
  }

  "Sha256.ofFile" should "report a missing file as Missing" in withTempDir { dir =>
    Sha256.ofFile(dir.resolve("nope.avsc")) shouldBe FileDigest.Missing
  }

  it should "report a directory in place of the file as Unreadable" in withTempDir { dir =>
    val sub = Files.createDirectory(dir.resolve("order-value-3.avsc"))
    Sha256.ofFile(sub) shouldBe a[FileDigest.Unreadable]
  }

  it should "report a file without read permission as Unreadable" in withTempDir { dir =>
    val file = dir.resolve("secret.avsc")
    Files.write(file, "x".getBytes(StandardCharsets.UTF_8))
    assume(file.getFileSystem.supportedFileAttributeViews.contains("posix"))
    try {
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("-w-------"))
      assume(!Files.isReadable(file))
      Sha256.ofFile(file) shouldBe a[FileDigest.Unreadable]
    } finally Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
  }

  it should "digest a readable file as the hash of its bytes" in withTempDir { dir =>
    val file  = dir.resolve("a.avsc")
    val bytes = """{"type":"string"}""".getBytes(StandardCharsets.UTF_8)
    Files.write(file, bytes)
    Sha256.ofFile(file) shouldBe FileDigest.Digest(Sha256.ofBytes(bytes))
  }

  it should "digest a file that is too large for one byte array" in withTempDir { dir =>
    val file = dir.resolve("huge.avsc")
    // 2 GiB of zeros, sparse where the filesystem allows it.
    Using.resource(new RandomAccessFile(file.toFile, "rw"))(_.setLength(1L << 31))
    Sha256.ofFile(file) shouldBe
      FileDigest.Digest("a7c744c13cc101ed66c29f672f92455547889cc586ce6d44fe76ae824958ea51")
  }
}
