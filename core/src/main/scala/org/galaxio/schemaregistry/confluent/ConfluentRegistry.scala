package org.galaxio.schemaregistry
package confluent

import io.confluent.kafka.schemaregistry.client.CachedSchemaRegistryClient
import io.confluent.kafka.schemaregistry.client.rest.RestService
import io.confluent.kafka.schemaregistry.client.rest.entities.Schema as RestSchema
import io.confluent.kafka.schemaregistry.client.rest.exceptions.RestClientException

import java.io.EOFException
import java.net.{SocketException, SocketTimeoutException, UnknownHostException}
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** The registry behind its REST API, read through Confluent's client. */
final class ConfluentRegistry(settings: ClientSettings) extends Registry {
  private val rest = RestService(settings.urls.asJava)

  private val configured = Option.when(settings.configs.nonEmpty)(CachedSchemaRegistryClient(rest, 1, settings.configs.asJava))

  rest.setHttpConnectTimeoutMs(settings.connectTimeout.toMillis.toInt)
  rest.setHttpReadTimeoutMs(settings.readTimeout.toMillis.toInt)

  def version(subject: String, version: Int): Either[RegistryError, Schema] =
    asked(s"reading version $version of $subject")(rest.getVersion(subject, version)).flatMap(toSchema)

  def latest(subject: String): Either[RegistryError, Schema] =
    asked(s"reading the latest version of $subject")(rest.getLatestVersion(subject)).flatMap(toSchema)

  def subjects(): Either[RegistryError, Seq[String]] =
    asked("listing the subjects")(rest.getAllSubjects()).map(_.asScala.toSeq)

  def close(): Unit = configured.fold(rest.close())(_.close())

  private def asked[A](what: String)(call: => A): Either[RegistryError, A] =
    Try(call).toEither.left.map(ConfluentRegistry.error(what, _, settings.redact))

  private def toSchema(answer: RestSchema): Either[RegistryError, Schema] =
    SchemaKind
      .fromRegistry(Option(answer.getSchemaType))
      .left
      .map(reason => RegistryError.Permanent(s"${answer.getSubject}: $reason"))
      .map { kind =>
        val references = Option(answer.getReferences)
          .fold(Seq.empty[SubjectVersion])(_.asScala.toSeq.map(of => SubjectVersion(of.getSubject, of.getVersion.intValue)))
        Schema(answer.getSubject, answer.getVersion.intValue, kind, answer.getSchema, references)
      }
}

object ConfluentRegistry {

  private val NoResponse = "org.apache.hc.core5.http.NoHttpResponseException"

  private[confluent] def error(what: String, cause: Throwable, redact: String => String = identity): RegistryError = {
    val message = redact(s"$what failed: ${cause.getClass.getSimpleName}: ${cause.getMessage}")
    cause match {
      case answer: RestClientException                                                         =>
        if (answer.getStatus == 429 || answer.getStatus >= 500) RegistryError.Transient(message)
        else RegistryError.Permanent(message)
      case _: (SocketException | SocketTimeoutException | UnknownHostException | EOFException) =>
        RegistryError.Transient(message)
      case other if other.getClass.getName == NoResponse                                       => RegistryError.Transient(message)
      case _                                                                                   => RegistryError.Permanent(message)
    }
  }
}
