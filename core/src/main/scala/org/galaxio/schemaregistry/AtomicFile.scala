package org.galaxio.schemaregistry

import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.StandardCopyOption.{ATOMIC_MOVE, REPLACE_EXISTING}
import java.nio.file.{AtomicMoveNotSupportedException, Files, Path}
import java.util.UUID

/** Writes a file so that a reader sees the old content or the new one, never a part of it. */
private[schemaregistry] object AtomicFile {

  /** A file beside the target, with the permissions of any new file, holding the content. */
  def stage(target: Path, content: String): Path = {
    val staged = target.resolveSibling(s".${UUID.randomUUID()}.tmp")
    try Files.writeString(staged, content, UTF_8)
    catch {
      case failed: IOException =>
        Files.deleteIfExists(staged)
        throw failed
    }
  }

  /** Puts a staged file in the place of the target. */
  def publish(staged: Path, target: Path): Unit = {
    try Files.move(staged, target, ATOMIC_MOVE, REPLACE_EXISTING)
    catch {
      case _: AtomicMoveNotSupportedException => Files.move(staged, target, REPLACE_EXISTING)
    }
    ()
  }

  def write(target: Path, content: String): Unit = {
    val staged = stage(target, content)
    try publish(staged, target)
    finally {
      Files.deleteIfExists(staged)
      ()
    }
  }
}
