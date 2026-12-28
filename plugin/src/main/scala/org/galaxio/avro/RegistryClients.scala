package org.galaxio.avro

import io.confluent.kafka.schemaregistry.client.{SchemaMetadata, SchemaRegistryClient}

import java.util.concurrent.{ConcurrentLinkedDeque, ConcurrentLinkedQueue}
import scala.jdk.CollectionConverters._
import scala.util.Try

/** The registry clients of one download run.
  *
  * Confluent's client reads a schema by version under a lock of its own, so one client serves such reads one at a time. Reads
  * by version that happen at the same time therefore get a client each; a client is created only when none is idle, so there
  * are never more of them than simultaneous reads.
  *
  * The latest version of a subject is always read through the `primary` client. That read takes no lock, and the client
  * remembers the answer for a while, so reads that follow each other closely agree and the registry is asked once.
  */
private[avro] final class RegistryClients private (
    val primary: SchemaRegistryClient,
    create: Option[() => SchemaRegistryClient],
) extends AutoCloseable {

  private val idle    = new ConcurrentLinkedDeque[SchemaRegistryClient](java.util.Collections.singletonList(primary))
  private val created = new ConcurrentLinkedQueue[SchemaRegistryClient]()

  def latest(subject: String): SchemaMetadata = primary.getLatestSchemaMetadata(subject)

  /** Runs a read by version with a client no other such read is using. */
  def pinned[A](read: SchemaRegistryClient => A): A =
    create match {
      case None         => read(primary)
      case Some(newOne) =>
        val client = Option(idle.pollFirst()).getOrElse(track(newOne()))
        try read(client)
        finally idle.addFirst(client)
    }

  /** Closes the clients created here. The `primary` one belongs to the caller. */
  override def close(): Unit = created.asScala.foreach(client => Try(client.close()))

  private def track(client: SchemaRegistryClient): SchemaRegistryClient = {
    created.add(client)
    client
  }
}

private[avro] object RegistryClients {

  /** Every read goes through the given client: for callers that bring their own. */
  def single(client: SchemaRegistryClient): RegistryClients = new RegistryClients(client, None)

  /** Starts with `primary` and creates further clients as simultaneous reads need them. */
  def growing(primary: SchemaRegistryClient)(create: () => SchemaRegistryClient): RegistryClients =
    new RegistryClients(primary, Some(create))
}
