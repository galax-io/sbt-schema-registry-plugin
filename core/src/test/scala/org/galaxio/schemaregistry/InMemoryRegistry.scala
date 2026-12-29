package org.galaxio.schemaregistry

import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

/** One request the registry got. */
enum RegistryCall {
  case Version(subject: String, version: Int)
  case Latest(subject: String)
  case Subjects
}

/** A registry that holds its schemas in memory, records every request and fails the ones it is told to. */
final class InMemoryRegistry(schemas: Seq[Schema], failures: Map[RegistryCall, RegistryError] = Map.empty) extends Registry {
  private val recorded = new ConcurrentLinkedQueue[RegistryCall]

  def calls: Seq[RegistryCall] = recorded.asScala.toSeq

  private def answer[A](call: RegistryCall, value: => Option[A]): Either[RegistryError, A] = {
    recorded.add(call)
    failures.get(call).toLeft(value).flatMap(_.toRight(RegistryError.Permanent(s"not found: $call")))
  }

  def version(subject: String, version: Int): Either[RegistryError, Schema] =
    answer(RegistryCall.Version(subject, version), schemas.find(s => s.subject == subject && s.version == version))

  def latest(subject: String): Either[RegistryError, Schema] =
    answer(RegistryCall.Latest(subject), schemas.filter(_.subject == subject).maxByOption(_.version))

  def subjects(): Either[RegistryError, Seq[String]] =
    answer(RegistryCall.Subjects, Some(schemas.map(_.subject).distinct.sorted))

  def close(): Unit = ()
}
