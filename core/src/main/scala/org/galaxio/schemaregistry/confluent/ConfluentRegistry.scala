package org.galaxio.schemaregistry
package confluent

import io.confluent.kafka.schemaregistry.client.CachedSchemaRegistryClient
import io.confluent.kafka.schemaregistry.client.rest.RestService
import io.confluent.kafka.schemaregistry.client.rest.entities.requests.{RegisterSchemaRequest, RegisterSchemaResponse}
import io.confluent.kafka.schemaregistry.client.rest.entities.{Schema as RestSchema, SchemaReference as RestReference}
import io.confluent.kafka.schemaregistry.client.rest.exceptions.RestClientException

import java.io.{EOFException, IOException}
import java.net.{ConnectException, SocketException, SocketTimeoutException, UnknownHostException}
import java.util.concurrent.ConcurrentHashMap
import java.util.function.BiFunction
import javax.net.ssl.{SSLHandshakeException, SSLPeerUnverifiedException}
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try}

/** The registry behind its REST API, through Confluent's client. The client fails over between the addresses by itself and so
  * would send a write twice: a write goes to one address, and after a passing failure the next one goes to the next.
  */
final class ConfluentRegistry(settings: ClientSettings) extends PublishingRegistry, AdministeredRegistry {

  private val issued = ConcurrentHashMap.newKeySet[String]()

  private def redact(text: String): String = settings.redact(text, issued.asScala)

  private final class Client(urls: Seq[String]) extends AutoCloseable {
    val rest: RestService = RememberingRestService(urls, token => { val _ = issued.add(token) })

    private val configured =
      Option.when(settings.configs.nonEmpty)(CachedSchemaRegistryClient(rest, 1, settings.configs.asJava))

    rest.setHttpConnectTimeoutMs(settings.connectTimeout.toMillis.toInt)
    rest.setHttpReadTimeoutMs(settings.readTimeout.toMillis.toInt)

    def close(): Unit = configured.fold(rest.close())(_.close())
  }

  private val addresses = settings.urls.distinct
  private val reads     = Client(addresses)
  private val writers   = {
    val own: String => Client = if (addresses.sizeIs > 1) url => Client(Seq(url)) else _ => reads
    addresses.map(url => url -> own(url)).toMap
  }

  def version(subject: String, version: Int): Either[RegistryError, Schema] =
    asked(s"reading version $version of $subject")(reads.rest.getVersion(subject, version)).flatMap(ConfluentRegistry.toSchema)

  def latest(subject: String): Either[RegistryError, Schema] =
    asked(s"reading the latest version of $subject")(reads.rest.getLatestVersion(subject)).flatMap(ConfluentRegistry.toSchema)

  def subjects(): Either[RegistryError, Seq[String]] =
    asked("listing the subjects")(reads.rest.getAllSubjects())
      .flatMap(ConfluentRegistry.toSubjects)
      .map(_.map(settings.unqualified))

  def register(subject: String, draft: Draft): Either[RegistryError, Registered] =
    written(s"registering $subject")(_.registerSchema(ConfluentRegistry.request(draft), subject, draft.normalize))
      .flatMap(ConfluentRegistry.toRegistered)

  private def written[A](what: String)(write: RestService => A): Either[RegistryError, A] = {
    val (address, outcome) = sent(write, writers.size - 1)
    outcome.toEither.left.map(failedWrite(address, what, _))
  }

  /** A write that may have passed makes the next request go to the next address. */
  private def failedWrite(address: String, what: String, cause: Throwable): RegistryError = {
    val failed = ConfluentRegistry.writeError(what, cause, redact)
    failed match {
      case _: RegistryError.Transient => passOver(address)
      case _                          => ()
    }
    failed
  }

  /** A write goes to the address that a read would ask now, and tells which one. A connection or a handshake that fails has
    * sent nothing, so the write goes on to the next address at once, as a read does.
    */
  @tailrec private def sent[A](write: RestService => A, untried: Int): (String, Try[A]) = {
    val address = reads.rest.getBaseUrls.current()
    Try(write(writers(address).rest)) match {
      case Failure(_: ConfluentRegistry.NothingSent) if untried > 0 =>
        passOver(address)
        sent(write, untried - 1)
      case outcome                                                  => (address, outcome)
    }
  }

  private def passOver(address: String): Unit = reads.rest.getBaseUrls.fail(address)

  def find(subject: String, draft: Draft): Either[RegistryError, Found] =
    Try(reads.rest.lookUpSubjectVersion(ConfluentRegistry.request(draft), subject, draft.normalize, false)) match {
      case Success(answer) => ConfluentRegistry.toFound(answer)
      case Failure(cause)  =>
        ConfluentRegistry.absent(cause).toRight(ConfluentRegistry.error(s"looking $subject up", cause, redact))
    }

  /** Against the versions that the level of the subject names: the client's own check asks about the latest version only. */
  def check(subject: String, draft: Draft): Either[RegistryError, Seq[String]] =
    asked(s"checking $subject")(
      reads.rest.testCompatibility(ConfluentRegistry.request(draft), subject, None.orNull, draft.normalize, true),
    ).flatMap(ConfluentRegistry.toSubjects)

  def versions(subject: String, deleted: Boolean): Either[RegistryError, Seq[Int]] =
    Try(reads.rest.getAllVersions(RestService.DEFAULT_REQUEST_PROPERTIES, subject, deleted)) match {
      case Success(answer)                                          => ConfluentRegistry.toVersions(answer)
      case Failure(cause) if ConfluentRegistry.noSuchSubject(cause) => Right(Seq.empty)
      case Failure(cause)                                           =>
        Left(ConfluentRegistry.error(s"listing the versions of $subject", cause, redact))
    }

  def level(subject: Option[String]): Either[RegistryError, Option[String]] =
    Try(reads.rest.getConfig(RestService.DEFAULT_REQUEST_PROPERTIES, subject.orNull)) match {
      case Success(config)                                    => Right(Option(config).flatMap(set => Option(set.getCompatibilityLevel)))
      case Failure(cause) if ConfluentRegistry.noLevel(cause) => Right(None)
      case Failure(cause)                                     =>
        Left(ConfluentRegistry.error("reading a compatibility level", cause, redact))
    }

  def setLevel(subject: Option[String], level: CompatibilityLevel): Either[RegistryError, Unit] =
    written(s"setting the compatibility level of ${subject.getOrElse("the registry")}")(
      _.updateCompatibility(level.written, subject.orNull),
    ).map(_ => ())

  def delete(subject: String, version: Option[Int], permanent: Boolean): Either[RegistryError, Deleted] = {
    val asked              = version.fold(subject)(number => s"version $number of $subject")
    val (address, outcome) = sent(deletion(subject, version, permanent), writers.size - 1)

    outcome match {
      case Success(numbers) => ConfluentRegistry.toVersions(numbers).map(Deleted.Versions(_))
      case Failure(cause)   =>
        ConfluentRegistry
          .otherDeletion(cause, redact)
          .fold[Either[RegistryError, Deleted]](Left(failedWrite(address, s"deleting $asked", cause)))(Right(_))
    }
  }

  private def deletion(subject: String, version: Option[Int], permanent: Boolean): RestService => java.util.List[Integer] = {
    val properties = RestService.DEFAULT_REQUEST_PROPERTIES

    version match {
      case None         => _.deleteSubject(properties, subject, permanent)
      case Some(number) =>
        rest => java.util.Arrays.asList(rest.deleteSchemaVersion(properties, subject, number.toString, permanent))
    }
  }

  def close(): Unit = (reads +: writers.values.toSeq).distinct.foreach(_.close())

  private def asked[A](what: String)(call: => A): Either[RegistryError, A] =
    Try(call).toEither.left.map(ConfluentRegistry.error(what, _, redact))
}

object ConfluentRegistry {

  private val NoResponse   = "org.apache.hc.core5.http.NoHttpResponseException"
  private val NoSubject    = 40401
  private val NoSuchSchema = 40403
  private val NoLevel      = 40408
  private val SoftAlready  = Set(40404, 40406)
  private val StillLive    = Set(40405, 40407)
  private val CausesAtMost = 8
  private val AllowedUrls  = "org.apache.kafka.sasl.oauthbearer.allowed.urls"

  /** A client that fits the settings, or why one cannot be built. */
  private[schemaregistry] def opened(settings: ClientSettings): Either[String, ConfluentRegistry] =
    Try {
      settings.tokenAddress.foreach(allow)
      ConfluentRegistry(settings)
    }.toEither.left.map(failure => settings.redact(s"the registry client cannot be set up: ${failure.getMessage}"))

  /** Kafka asks for a token only at an address on this list, which is empty until someone names one. The address the build
    * names is put on it, beside what is there, and stays for as long as the JVM of sbt lives.
    */
  private def allow(address: String): Unit = {
    val added: BiFunction[Object, Object, Object] = (listed, one) => {
      val entries = listed.toString.split(',').toSeq.map(_.trim).filter(_.nonEmpty)
      if (entries.contains(one.toString)) listed else (entries :+ one.toString).mkString(",")
    }
    System.getProperties.merge(AllowedUrls, address, added)
    ()
  }

  private[confluent] def error(what: String, cause: Throwable, redact: String => String = identity): RegistryError = {
    val message = redact(s"$what failed: ${cause.getClass.getSimpleName}: ${cause.getMessage}")
    val trace   = Some(redacted(cause, redact, CausesAtMost))
    cause match {
      case answer: RestClientException                                                         =>
        if (answer.getStatus == 429 || answer.getStatus >= 500) RegistryError.Transient(message, trace)
        else RegistryError.Permanent(message, trace)
      case _: (SocketException | SocketTimeoutException | UnknownHostException | EOFException) =>
        RegistryError.Transient(message, trace)
      case other if other.getClass.getName == NoResponse                                       =>
        RegistryError.Transient(message, trace)
      case _                                                                                   => RegistryError.Permanent(message, trace)
    }
  }

  /** A connection that was not made or a failed handshake, after which the registry has got nothing. */
  private type NothingSent = ConnectException | UnknownHostException | SSLHandshakeException | SSLPeerUnverifiedException

  /** The failure of a write. An answer that is cut off or cannot be read says nothing about whether the registry wrote, so it
    * is one that may pass: the schema is looked up before it is written again.
    */
  private[confluent] def writeError(what: String, cause: Throwable, redact: String => String = identity): RegistryError = {
    val failed = error(what, cause, redact)
    cause match {
      case _: NothingSent => failed
      case _: IOException => RegistryError.Transient(failed.message, failed.cause)
      case _              => failed
    }
  }

  /** The failure and what caused it, as texts with no secret and the traces they had. */
  private def redacted(cause: Throwable, redact: String => String, causes: Int): Throwable = {
    val behind = Option(cause.getCause).filter(_ => causes > 0).map(redacted(_, redact, causes - 1))
    val copy   = new RuntimeException(redact(cause.toString), behind.orNull)
    copy.setStackTrace(cause.getStackTrace)
    copy
  }

  private val incomplete = RegistryError.Permanent("the registry gave an incomplete answer")

  private[confluent] def typeName(kind: SchemaKind): String =
    kind match {
      case SchemaKind.Avro     => "AVRO"
      case SchemaKind.Protobuf => "PROTOBUF"
      case SchemaKind.Json     => "JSON"
    }

  private[confluent] def reference(to: Reference): RestReference =
    new RestReference(to.name, to.subject, Integer.valueOf(to.version))

  private def request(draft: Draft): RegisterSchemaRequest = {
    val request = new RegisterSchemaRequest()
    request.setSchema(draft.body)
    request.setSchemaType(typeName(draft.kind))
    request.setReferences(draft.references.map(reference).asJava)
    request
  }

  private[confluent] def toRegistered(answer: RegisterSchemaResponse): Either[RegistryError, Registered] =
    Option(answer).toRight(incomplete).map(written => Registered(written.getId, Option(written.getVersion).map(_.intValue)))

  private[confluent] def toFound(answer: RestSchema): Either[RegistryError, Found] = {
    val found = for {
      schema  <- Option(answer)
      id      <- Option(schema.getId)
      version <- Option(schema.getVersion)
    } yield Found.Version(id.intValue, version.intValue)

    found.toRight(incomplete)
  }

  /** What a refused lookup says is not there, if that is what it says. */
  private[confluent] def absent(cause: Throwable): Option[Found] =
    cause match {
      case answer: RestClientException if answer.getErrorCode == NoSubject    => Some(Found.NoSubject)
      case answer: RestClientException if answer.getErrorCode == NoSuchSchema => Some(Found.Unregistered)
      case _                                                                  => None
    }

  private[confluent] def noSuchSubject(cause: Throwable): Boolean =
    cause match {
      case answer: RestClientException => answer.getErrorCode == NoSubject
      case _                           => false
    }

  /** A refusal that says no level is set: registries older than 7.4 name the subject as missing instead. */
  private[confluent] def noLevel(cause: Throwable): Boolean =
    cause match {
      case answer: RestClientException => answer.getErrorCode == NoLevel || answer.getErrorCode == NoSubject
      case _                           => false
    }

  /** A refusal that asks for the other kind of deletion. */
  private[confluent] def otherDeletion(cause: Throwable, redact: String => String): Option[Deleted] =
    cause match {
      case answer: RestClientException if SoftAlready(answer.getErrorCode) =>
        Some(Deleted.SoftAlready(redact(answer.getMessage)))
      case answer: RestClientException if StillLive(answer.getErrorCode)   =>
        Some(Deleted.StillLive(redact(answer.getMessage)))
      case _                                                               => None
    }

  private[confluent] def toVersions(answer: java.util.List[Integer]): Either[RegistryError, Seq[Int]] =
    Option(answer)
      .map(_.asScala.toSeq)
      .filter(_.forall(Option(_).isDefined))
      .map(_.map(_.intValue))
      .toRight(incomplete)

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
      } yield Reference(Option(of.getName).getOrElse(subject), subject, version.intValue)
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
