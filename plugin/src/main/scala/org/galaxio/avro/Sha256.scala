package org.galaxio.avro

import java.io.InputStream
import java.nio.file.{Files, NoSuchFileException, Path}
import java.security.MessageDigest
import scala.util.{Failure, Success, Try, Using}

/** What reading a cached schema file gave. */
private[avro] sealed trait FileDigest extends Product with Serializable

private[avro] object FileDigest {

  /** The read failed with `NoSuchFileException`. */
  case object Missing extends FileDigest

  /** Any other read failure: no permission, a directory in place of the file. */
  final case class Unreadable(cause: Throwable) extends FileDigest

  /** The file was read; `sha256` is 64 lowercase hex characters. */
  final case class Digest(sha256: String) extends FileDigest
}

private[avro] object Sha256 {

  private val BufferSize = 64 * 1024

  def ofBytes(bytes: Array[Byte]): String = hex(newDigest().digest(bytes))

  /** Hashes the file through a bounded buffer: whatever took the cached file's place may be larger than memory. */
  def ofFile(path: Path): FileDigest =
    Try(Using.resource(Files.newInputStream(path))(ofStream)) match {
      case Success(sha256)                 => FileDigest.Digest(sha256)
      case Failure(_: NoSuchFileException) => FileDigest.Missing
      case Failure(e)                      => FileDigest.Unreadable(e)
    }

  private def ofStream(in: InputStream): String = {
    val digest = newDigest()
    val buffer = new Array[Byte](BufferSize)
    Iterator.continually(in.read(buffer)).takeWhile(_ >= 0).foreach(digest.update(buffer, 0, _))
    hex(digest.digest())
  }

  private def newDigest(): MessageDigest = MessageDigest.getInstance("SHA-256")

  private def hex(bytes: Array[Byte]): String = bytes.map(b => f"${b & 0xff}%02x").mkString
}
