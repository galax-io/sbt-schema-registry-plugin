package org.galaxio.schemaregistry

import org.scalatest.{BeforeAndAfterEach, Suite}

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.Comparator
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A folder of its own for every test, removed after it. */
trait TempFolder extends BeforeAndAfterEach { self: Suite =>
  private var created: Option[Path] = None // scalafix:ok DisableSyntax.var

  def folder: Path =
    created.getOrElse {
      val path = Files.createTempDirectory("schema-registry-test")
      created = Some(path)
      path
    }

  def write(name: String, content: String): Path = Files.writeString(folder.resolve(name), content, UTF_8)

  def fileNames: Seq[String] =
    Using.resource(Files.list(folder))(_.iterator().asScala.map(_.getFileName.toString).toSeq.sorted)

  override protected def afterEach(): Unit = {
    created.foreach { root =>
      Using.resource(Files.walk(root))(_.sorted(Comparator.reverseOrder[Path]).forEach(Files.delete(_)))
    }
    created = None
    super.afterEach()
  }
}
