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
    asked(s"reading version $version of $subject")(rest.getVersion(subject, version)).flatMap(ConfluentRegistry.toSchema)

  def latest(subject: String): Either[RegistryError, Schema] =
    asked(s"reading the latest version of $subject")(rest.getLatestVersion(subject)).flatMap(ConfluentRegistry.toSchema)

  def subjects(): Either[RegistryError, Seq[String]] =
    asked("listing the subjects")(rest.getAllSubjects()).flatMap(ConfluentRegistry.toSubjects)

  def close(): Unit = configured.fold(rest.close())(_.close())

  private def asked[A](what: String)(call: => A): Either[RegistryError, A] =
    Try(call).toEither.left.map(ConfluentRegistry.error(what, _, settings.redact))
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

  private val incomplete = RegistryError.Permanent("the registry gave an incomplete answer")

  private[confluent] def toSubjects(answer: java.util.List[String]): Either[RegistryError, Seq[String]] =
    Option(answer).map(_.asScala.toSeq).filter(_.forall(Option(_).isDefined)).toRight(incomplete)

  private[confluent] def toSchema(answer: RestSchema): Either[RegistryError, Schema] =
    Option(answer).toRight(incomplete).flatMap(read)

  private def read(answer: RestSchema): Either[RegistryError, Schema] = {
    val referred = Option(answer.getReferences).fold(Seq.empty)(_.asScala.toSeq).map { reference =>
      for {
        of      <- Option(reference)
        subject <- Option(of.getSubject)
        version <- Option(of.getVersion)
      } yield SubjectVersion(subject, version.intValue)
    }
    val whole    = for {
      subject <- Option(answer.getSubject)
      version <- Option(answer.getVersion)
      body    <- Option(answer.getSchema)
      _       <- Option.when(referred.forall(_.isDefined))(())
    } yield (subject, version.intValue, body)

    for {
      parts                   <- whole.toRight(incomplete)
      (subject, version, body) = parts
      kind                    <- SchemaKind
                                   .fromRegistry(Option(answer.getSchemaType))
                                   .left
                                   .map(reason => RegistryError.Permanent(s"$subject: $reason"))
    } yield Schema(subject, version, kind, body, referred.flatten)
  }
}
